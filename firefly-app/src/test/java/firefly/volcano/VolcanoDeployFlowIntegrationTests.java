package firefly.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.constant.BuildStatus;
import firefly.volcano.client.RunCommandSpec;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 一次构建从头走到尾：消息、部署记录、Job、Stage 和 Pipeline 的状态。 */
@ExtendWith(OutputCaptureExtension.class)
class VolcanoDeployFlowIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void aSuccessfulDeploymentCompletesThePipeline(CapturedOutput output) throws Exception {
        Long buildId =
            startDeployBuild(
                stage(textJob("build") + "," + deployJob("order-service")),
                stage(textJob("notify")));
        expectDownload();
        ecs.onResult(
            invocationId ->
                ecs.resultQueries().size() < 3
                    ? Optional.of(FakeVolcanoEcsClient.running())
                    : Optional.of(
                        FakeVolcanoEcsClient.finished("Success", 0, "from " + DOWNLOAD_URL)));

        processMessagesSuccessfully();

        assertEquals("SUCCESS/0", pipelineState(buildId));
        assertEquals(
            Map.of("demo-stage-0", "SUCCESS/0", "demo-stage-1", "SUCCESS/0"),
            stageStates(buildId));
        assertEquals(
            Map.of(
                "build", "SUCCESS/0", "order-service", "SUCCESS/0", "notify", "SUCCESS/0"),
            jobStates(buildId));

        // 向制品库服务取下载地址时没有事务，也没有绑定的连接。
        artifactService.verify();
        assertEquals(1, artifactService.calls().size());
        assertFalse(artifactService.calls().getFirst().transactionBound());

        RunCommandSpec command = onlyCommand();
        VolcanoDeployBuildEntity deployment = onlyDeployment(buildId);
        assertEquals(INSTANCE_ID, command.instanceId());
        assertEquals("root", command.username());
        assertEquals(60, command.timeoutSeconds());
        String script = decode(command.commandContent());
        assertTrue(script.contains("\nEXPECTED_SHA256='" + SHA256 + "'\n"));
        assertTrue(script.contains("\nEXPECTED_SIZE='" + SIZE + "'\n"));
        assertTrue(
            script.contains("\nexport FIREFLY_PIPELINE_BUILD_ID='" + buildId + "'\n"));
        assertTrue(script.contains(encode("systemctl restart order-service\n")));

        assertEquals(BuildStatus.SUCCESS, deployment.getStatus());
        assertEquals(DeployPhase.FINISHED, deployment.getPhase());
        assertEquals("SUCCESS", deployment.getResult());
        assertEquals(0, deployment.getExitCode());
        assertEquals(command.invocationName(), deployment.getInvocationName());
        assertEquals("ivk-1", deployment.getInvocationId());
        assertEquals("req-1", deployment.getProviderRequestId());
        assertTrue(deployment.getReleaseId().endsWith("-" + deployment.getId()));
        assertNotNull(deployment.getDispatchStartedAt());
        assertNotNull(deployment.getInvokedAt());
        assertNotNull(deployment.getFinishedAt());
        assertEquals(
            "from " + DOWNLOAD_URL.replace(SIGNATURE, "<redacted>"),
            deployment.getCommandOutput());

        assertNoSignature(output.getAll());
        assertSignatureIsNotStored();
    }

    @Test
    void aFailedDeploymentFailsThePipeline() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")), stage(textJob("next")));
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Failed", 3, "boom\n")));

        processMessagesSuccessfully();

        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(
            Map.of("demo-stage-0", "FAILURE/0", "demo-stage-1", "PENDING/0"),
            stageStates(buildId));
        assertEquals(
            Map.of("order-service", "FAILURE/0", "next", "PENDING/0"), jobStates(buildId));
        VolcanoDeployBuildEntity deployment = onlyDeployment(buildId);
        assertEquals(BuildStatus.FAILURE, deployment.getStatus());
        assertEquals("VOLCANO_DEPLOY_SCRIPT_FAILED", deployment.getErrorCode());
        assertEquals(3, deployment.getExitCode());
        assertEquals("boom\n", deployment.getCommandOutput());
    }

    /** 取不到下载地址：部署失败，错误码就是制品库服务给出的那一个，命令没有发出。 */
    @Test
    void anOverwrittenArtifactFailsTheDeployment() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        artifactService.expect(
            HttpMethod.POST,
            downloadUrlPath(ARTIFACT_NAME),
            error(409, "ARTIFACT_OVERWRITTEN", "Artifact was uploaded again"));

        processMessagesSuccessfully();

        assertEquals("FAILURE/0", pipelineState(buildId));
        VolcanoDeployBuildEntity deployment = onlyDeployment(buildId);
        assertEquals("ARTIFACT_OVERWRITTEN", deployment.getErrorCode());
        assertEquals("Artifact was uploaded again", deployment.getErrorMessage());
        assertEquals(DeployPhase.FINISHED, deployment.getPhase());
        assertEquals(List.of(), ecs.commands());
    }

    /**
     * Runner 抛出异常，而命令已经发出：不能把 Job 记成失败。Job 停在 RUNNING，Job 消息失败；人工
     * 重试这条消息之后接着查询结果，不再发送。
     */
    @Test
    void anInconclusiveRunIsResumedByRetryingItsMessage() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onResult(
            invocationId -> {
                throw new IllegalArgumentException("a bug in the result handling");
            });

        List<String> failed = processMessages();

        assertEquals(1, failed.size());
        assertEquals("RUNNING/0", pipelineState(buildId));
        assertEquals(Map.of("order-service", "RUNNING/0"), jobStates(buildId));
        VolcanoDeployBuildEntity deployment = onlyDeployment(buildId);
        assertEquals(BuildStatus.RUNNING, deployment.getStatus());
        assertEquals(DeployPhase.INVOKED, deployment.getPhase());
        assertEquals("", deployment.getResult());
        JsonNode message = jobMessage(failed.getFirst());
        assertEquals("FAILURE", message.path("processingStatus").asText());
        assertTrue(
            message
                .path("lastError")
                .asText()
                .contains("The deployment did not conclude with FAILURE"),
            message.toString());

        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "")));
        retryJobMessage(failed.getFirst())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.processingStatus").value("SUCCESS"));
        processMessagesSuccessfully();

        assertEquals("SUCCESS/0", pipelineState(buildId));
        assertEquals("SUCCESS", onlyDeployment(buildId).getResult());
        assertEquals(1, ecs.commands().size());
    }

    /** 结论已经写下，而 Runner 之后抛出了异常：框架要记的是失败，与记录不同，同样不接受。 */
    @Test
    void theRecordedResultWinsOverAnExceptionOfTheRunner() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onResult(
            invocationId -> {
                jdbcTemplate.update(
                    "UPDATE volcano_deploy_build SET phase = 'FINISHED', result = 'SUCCESS'"
                        + " WHERE invocation_id = ?",
                    invocationId);
                throw new IllegalStateException("thrown after the result was recorded");
            });

        List<String> failed = processMessages();

        assertEquals(1, failed.size());
        assertEquals(Map.of("order-service", "RUNNING/0"), jobStates(buildId));

        retryJobMessage(failed.getFirst())
            .andExpect(jsonPath("$.processingStatus").value("SUCCESS"));
        processMessagesSuccessfully();

        assertEquals("SUCCESS/0", pipelineState(buildId));
        assertEquals(BuildStatus.SUCCESS, onlyDeployment(buildId).getStatus());
        assertEquals(1, ecs.commands().size());
    }

    /**
     * 服务在 RunCommand 返回之前停了：消息停在 PROCESSING，部署记录停在 DISPATCHING。按恢复步骤
     * 重置并重试这条消息，按作业名称找到已经发出的命令，不再发送。
     */
    @Test
    void aStoppedServiceResumesTheSameCommand() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onRunCommand(
            spec -> {
                // Error 不会被当成处理失败，效果和进程停止一样：什么都来不及记录。
                throw new ProcessStopped();
            });
        assertThrows(ProcessStopped.class, this::processMessages);

        VolcanoDeployBuildEntity stopped = onlyDeployment(buildId);
        assertEquals(DeployPhase.DISPATCHING, stopped.getPhase());
        assertEquals(onlyCommand().invocationName(), stopped.getInvocationName());
        Map<String, Object> message =
            jdbcTemplate.queryForMap(
                "SELECT message_uuid, processor_id FROM job_message"
                    + " WHERE processing_status = 'PROCESSING'");
        // 认领的时间往前拨，代替等待那一次调用的超时。
        jdbcTemplate.update(
            "UPDATE volcano_deploy_build SET dispatch_started_at ="
                + " dispatch_started_at - INTERVAL 1 MINUTE WHERE id = ?",
            stopped.getId());
        ecs.onLookup(
            name ->
                name.equals(stopped.getInvocationName())
                    ? Optional.of("ivk-found")
                    : Optional.empty());

        mockMvc
            .perform(
                post(
                        "/admin/kafka-messages/JOB/{uuid}/reset-processing",
                        message.get("message_uuid"))
                    .param("processorID", (String) message.get("processor_id")))
            .andExpect(status().isOk());
        retryJobMessage((String) message.get("message_uuid"))
            .andExpect(jsonPath("$.processingStatus").value("SUCCESS"));
        processMessagesSuccessfully();

        assertEquals("SUCCESS/0", pipelineState(buildId));
        assertEquals("ivk-found", onlyDeployment(buildId).getInvocationId());
        assertEquals(1, ecs.commands().size());
        assertEquals(List.of("ivk-found"), ecs.resultQueries());
    }

    /** 不知道命令有没有发出，按名称也找不到：失败，错误码说明需要人工核对，没有重发。 */
    @Test
    void anUnknownDispatchFailsWithoutSendingAgain() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onRunCommand(
            spec -> {
                throw FakeVolcanoEcsClient.failure("RunCommand", Kind.UNKNOWN);
            });

        processMessagesSuccessfully();

        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals("VOLCANO_DISPATCH_UNKNOWN", onlyDeployment(buildId).getErrorCode());
        assertEquals(1, ecs.commands().size());
        assertTrue(ecs.lookups().size() > 1, "looked up until the window ended");
    }

    /** 同一个 Stage 里两个部署 Job 各自有记录和命令，互不影响。 */
    @Test
    void parallelDeployJobsAreIndependent() throws Exception {
        Long buildId =
            startDeployBuild(stage(deployJob("order-service"), deployJob("billing")));
        expectDownload();
        expectDownload();
        ecs.onResult(
            invocationId ->
                Optional.of(
                    invocationId.equals("ivk-1")
                        ? FakeVolcanoEcsClient.finished("Failed", 7, "")
                        : FakeVolcanoEcsClient.finished("Success", 0, "")));

        processMessagesSuccessfully();

        // 两个 Job 都执行了，其中一个失败，Stage 等它们都结束才失败。
        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(
            Map.of("order-service", "FAILURE/0", "billing", "SUCCESS/0"), jobStates(buildId));
        assertEquals(2, ecs.commands().size());
        List<VolcanoDeployBuildEntity> deployments = deployments(buildId);
        assertEquals(
            List.of("FAILURE", "SUCCESS"),
            deployments.stream().map(VolcanoDeployBuildEntity::getResult).toList());
        assertEquals(
            ecs.commands().stream().map(RunCommandSpec::invocationName).toList(),
            deployments.stream().map(VolcanoDeployBuildEntity::getInvocationName).toList());
        assertNotEquals(
            deployments.getFirst().getInvocationName(), deployments.getLast().getInvocationName());
    }

    private RunCommandSpec onlyCommand() {
        assertEquals(1, ecs.commands().size());
        return ecs.commands().getFirst();
    }

    private JsonNode jobMessage(String messageUUID) throws Exception {
        return objectMapper.readTree(
            mockMvc
                .perform(get("/admin/kafka-messages/JOB/{uuid}", messageUUID))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static final class ProcessStopped extends Error {

    }
}
