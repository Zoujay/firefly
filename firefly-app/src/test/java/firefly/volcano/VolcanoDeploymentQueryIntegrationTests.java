package firefly.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** GET /pipeline-builds/{id}/deployments */
@ExtendWith(OutputCaptureExtension.class)
class VolcanoDeploymentQueryIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void returnsEveryAttemptOfEveryDeployJob(CapturedOutput output) throws Exception {
        Long buildId =
            startDeployBuild(stage(deployJob("order-service")), stage(deployJob("billing")));
        expectDownload();
        ecs.onResult(
            invocationId ->
                Optional.of(
                    FakeVolcanoEcsClient.finished("Failed", 3, "cannot read " + DOWNLOAD_URL)));
        processMessagesSuccessfully();

        JsonNode failed = deploymentsOf(buildId);

        assertEquals(
            List.of(
                "pipelineBuildId",
                "pipelineBuildStatus",
                "executionAttempt",
                "artifact",
                "deployments"),
            fieldNames(failed));
        assertEquals(buildId, failed.path("pipelineBuildId").asLong());
        assertEquals("FAILURE", failed.path("pipelineBuildStatus").asText());
        assertEquals(0, failed.path("executionAttempt").asInt());
        assertEquals(
            objectMapper.readTree(
                """
                {
                  "repositoryName": "demo",
                  "artifactName": "order-service-1.8.2.jar",
                  "version": "1.8.2",
                  "snapshot": false,
                  "sizeBytes": %d,
                  "sha256": "%s"
                }
                """
                    .formatted(SIZE, SHA256)),
            objectMapper.readTree(failed.path("artifact").toString()));

        VolcanoDeployBuildEntity record = deployments(buildId).getFirst();
        JsonNode deployment = failed.path("deployments").path(0);
        assertEquals(
            List.of(
                "jobBuildId",
                "jobName",
                "executionAttempt",
                "instanceId",
                "appName",
                "phase",
                "result",
                "errorCode",
                "errorMessage",
                "exitCode",
                "providerErrorCode",
                "providerErrorMessage",
                "providerRequestId",
                "invocationName",
                "invocationId",
                "releaseId",
                "output",
                "dispatchStartedAt",
                "finishedAt",
                "timeoutSeconds"),
            fieldNames(deployment));
        assertEquals(record.getJobBuildId(), deployment.path("jobBuildId").asLong());
        assertEquals("order-service", deployment.path("jobName").asText());
        assertEquals(INSTANCE_ID, deployment.path("instanceId").asText());
        assertEquals("FINISHED", deployment.path("phase").asText());
        assertEquals("FAILURE", deployment.path("result").asText());
        assertEquals("VOLCANO_DEPLOY_SCRIPT_FAILED", deployment.path("errorCode").asText());
        assertEquals("deploy script exited with 3", deployment.path("errorMessage").asText());
        assertEquals(3, deployment.path("exitCode").asInt());
        assertEquals("req-1", deployment.path("providerRequestId").asText());
        assertEquals("ivk-1", deployment.path("invocationId").asText());
        assertEquals(record.getInvocationName(), deployment.path("invocationName").asText());
        assertEquals(
            record.getFinishedAt().toInstant(ZoneOffset.UTC),
            Instant.parse(deployment.path("finishedAt").asText()));
        assertTrue(deployment.path("output").asText().endsWith("?<redacted>"));
        // 这个部署 Job 配置的超时（pluginRaw 里的 60 秒）。
        assertEquals(60, deployment.path("timeoutSeconds").asInt());

        // 还没有轮到的那一个：没有结论，也没有作业名称；超时照样有。
        JsonNode notReached = failed.path("deployments").path(1);
        assertEquals("billing", notReached.path("jobName").asText());
        assertEquals("PENDING", notReached.path("phase").asText());
        assertEquals("", notReached.path("result").asText());
        assertTrue(notReached.path("invocationName").isNull());
        assertTrue(notReached.path("output").isNull());
        assertTrue(notReached.path("finishedAt").isNull());
        assertEquals(60, notReached.path("timeoutSeconds").asInt());

        // 重试之后，同一个 Job 的几次尝试排在一起，当前的在前。
        retryBuild(buildId).andExpect(status().isOk());
        artifactService.reset();
        expectDownload();
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "")));
        processMessagesSuccessfully();

        JsonNode succeeded = deploymentsOf(buildId);

        assertEquals("SUCCESS", succeeded.path("pipelineBuildStatus").asText());
        assertEquals(1, succeeded.path("executionAttempt").asInt());
        List<String> summaries = new ArrayList<>();
        for (JsonNode each : succeeded.path("deployments")) {
            summaries.add(
                each.path("jobName").asText()
                    + "/" + each.path("executionAttempt").asInt()
                    + "/" + each.path("phase").asText()
                    + "/" + each.path("result").asText());
        }
        assertEquals(
            List.of(
                "order-service/1/FINISHED/SUCCESS",
                "order-service/0/FINISHED/FAILURE",
                "billing/1/FINISHED/SUCCESS",
                "billing/0/PENDING/"),
            summaries);

        for (String response : List.of(failed.toString(), succeeded.toString())) {
            assertNoSignature(response);
            assertFalse(response.contains("systemctl"), "the deploy script must not be returned");
        }
        assertNoSignature(output.getAll());
        assertSignatureIsNotStored();
    }

    /** 火山拒绝时，原始的错误码和消息也能查到。 */
    @Test
    void returnsTheErrorOfVolcano() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onRunCommand(
            spec -> {
                throw FakeVolcanoEcsClient.failure("RunCommand", Kind.REJECTED);
            });
        processMessagesSuccessfully();

        JsonNode deployment = deploymentsOf(buildId).path("deployments").path(0);

        assertEquals("VOLCANO_RUN_COMMAND_REJECTED", deployment.path("errorCode").asText());
        assertEquals("AccessDenied", deployment.path("providerErrorCode").asText());
        assertEquals("no permission", deployment.path("providerErrorMessage").asText());
        assertEquals("req-denied", deployment.path("providerRequestId").asText());
        assertEquals("", deployment.path("invocationId").asText());
        assertTrue(deployment.path("exitCode").isNull());
    }

    @Test
    void returnsNotFoundWithoutADeployment() throws Exception {
        Long withoutDeployJob = startDeployBuild(stage(textJob("build")));

        for (Long buildId : List.of(withoutDeployJob, Long.MAX_VALUE)) {
            expectError(
                mockMvc.perform(get("/pipeline-builds/{id}/deployments", buildId)),
                404,
                "VOLCANO_DEPLOYMENT_NOT_FOUND");
        }
    }

    private JsonNode deploymentsOf(Long buildId) throws Exception {
        return objectMapper.readTree(
            mockMvc
                .perform(get("/pipeline-builds/{id}/deployments", buildId))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
