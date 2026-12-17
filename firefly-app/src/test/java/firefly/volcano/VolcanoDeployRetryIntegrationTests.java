package firefly.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.bean.vo.response.PipelineRetryResponse;
import firefly.constant.BuildStatus;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.pipelinebuild.PipelineRetryNotAllowedException;
import firefly.volcano.client.RunCommandSpec;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.plugin.VolcanoDeployPluginBuild;
import firefly.volcano.service.DeployOutcome;
import firefly.volcano.service.VolcanoDeployRecordService;
import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import jakarta.servlet.ServletException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.json.JsonCompareMode;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 重试含部署 Job 的构建：没有成功的部署 Job 再部署一次，用新的一条部署记录，旧的留着。 */
class VolcanoDeployRetryIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    @Autowired
    private IPipelineBuildService pipelineBuildService;

    @Autowired
    private VolcanoDeployRecordService recordService;

    @Autowired
    private VolcanoDeployPluginBuild pluginBuild;

    /** 部署脚本失败之后修好目标机再重试：再发送一条新的命令，部署的是同一份制品快照。 */
    @Test
    void redeploysAfterAFailedDeployment() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")), stage(textJob("next")));
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Failed", 3, "boom\n")));
        processMessagesSuccessfully();
        assertEquals("FAILURE/0", pipelineState(buildId));
        VolcanoDeployBuildEntity first = onlyDeployment(buildId);

        retryBuild(buildId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.pipelineBuildID").value(buildId))
            .andExpect(jsonPath("$.executionAttempt").value(1));

        // 重试的事务里只准备了新的记录，还没有部署。
        List<VolcanoDeployBuildEntity> prepared = deployments(buildId);
        assertEquals(2, prepared.size());
        assertEquals(1, prepared.getFirst().getExecutionAttempt());
        assertEquals(BuildStatus.PENDING, prepared.getFirst().getStatus());
        assertEquals(DeployPhase.PENDING, prepared.getFirst().getPhase());
        assertNull(prepared.getFirst().getInvocationName());
        assertEquals(1, ecs.commands().size());

        artifactService.reset();
        artifactService.expect(
            HttpMethod.POST,
            downloadUrlPath(ARTIFACT_NAME),
            json("{\"url\": \"" + DOWNLOAD_URL + "\", \"expiresAt\": \"2026-12-17T09:10:00Z\"}"),
            content()
                .json(
                    "{\"sha256\": \"" + SHA256 + "\", \"sizeBytes\": " + SIZE + "}",
                    JsonCompareMode.STRICT));
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "ok\n")));
        processMessagesSuccessfully();

        artifactService.verify();
        assertEquals("SUCCESS/1", pipelineState(buildId));
        assertEquals(
            Map.of("demo-stage-0", "SUCCESS/1", "demo-stage-1", "SUCCESS/1"),
            stageStates(buildId));
        assertEquals(
            Map.of("order-service", "SUCCESS/1", "next", "SUCCESS/1"), jobStates(buildId));

        List<VolcanoDeployBuildEntity> deployments = deployments(buildId);
        VolcanoDeployBuildEntity second = deployments.getFirst();
        assertEquals(2, deployments.size());
        assertEquals(first, deployments.getLast(), "the previous record is unchanged");
        assertEquals("SUCCESS", second.getResult());
        assertEquals(BuildStatus.SUCCESS, second.getStatus());
        assertEquals("ivk-2", second.getInvocationId());
        assertEquals(first.getPluginId(), second.getPluginId());
        assertEquals(first.getJobBuildId(), second.getJobBuildId());
        assertEquals(buildId, second.getPipelineBuildId());

        List<String> names = ecs.commands().stream().map(RunCommandSpec::invocationName).toList();
        assertEquals(List.of(first.getInvocationName(), second.getInvocationName()), names);
        assertNotEquals(names.getFirst(), names.getLast());
        assertNotEquals(first.getReleaseId(), second.getReleaseId());
    }

    /** 部署已经成功，失败的是别的 Job：重试时不再部署。 */
    @Test
    void doesNotRepeatASuccessfulDeployment() throws Exception {
        doReturn(BuildStatus.FAILURE).when(textPluginRunner).run(any());
        Long buildId = startDeployBuild(stage(deployJob("order-service") + "," + textJob("smoke")));
        expectDownload();
        processMessagesSuccessfully();
        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(
            Map.of("order-service", "SUCCESS/0", "smoke", "FAILURE/0"), jobStates(buildId));
        VolcanoDeployBuildEntity deployment = onlyDeployment(buildId);

        doCallRealMethod().when(textPluginRunner).run(any());
        retryBuild(buildId).andExpect(status().isOk());
        processMessagesSuccessfully();

        assertEquals("SUCCESS/1", pipelineState(buildId));
        assertEquals(
            Map.of("order-service", "SUCCESS/0", "smoke", "SUCCESS/1"), jobStates(buildId));
        assertEquals(deployment, onlyDeployment(buildId));
        assertEquals(1, ecs.commands().size());
    }

    /** 上一次还没有轮到部署 Job，流水线就失败了：重试时照常部署，留下一条没有用过的旧记录。 */
    @Test
    void deploysAJobThatWasNotReachedBefore() throws Exception {
        doReturn(BuildStatus.FAILURE).when(textPluginRunner).run(any());
        Long buildId = startDeployBuild(stage(textJob("build") + "," + deployJob("order-service")));
        processMessagesSuccessfully();
        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(DeployPhase.PENDING, onlyDeployment(buildId).getPhase());
        assertEquals(List.of(), ecs.commands());

        doCallRealMethod().when(textPluginRunner).run(any());
        retryBuild(buildId).andExpect(status().isOk());
        expectDownload();
        processMessagesSuccessfully();

        assertEquals("SUCCESS/1", pipelineState(buildId));
        List<VolcanoDeployBuildEntity> deployments = deployments(buildId);
        assertEquals(
            List.of(DeployPhase.FINISHED, DeployPhase.PENDING),
            deployments.stream().map(VolcanoDeployBuildEntity::getPhase).toList());
        assertEquals(1, ecs.commands().size());
    }

    /** 上一次的结果不清楚：重试直接发送新的命令，不去查上一次的命令。 */
    @ParameterizedTest
    @CsvSource({
        "true, VOLCANO_DISPATCH_UNKNOWN",
        "false, VOLCANO_DEPLOY_RESULT_UNKNOWN"
    })
    void redeploysDirectlyAfterAnUnknownResult(boolean dispatchUnknown, String errorCode)
        throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        if (dispatchUnknown) {
            ecs.onRunCommand(
                spec -> {
                    throw FakeVolcanoEcsClient.failure("RunCommand", Kind.UNKNOWN);
                });
        } else {
            ecs.onResult(
                invocationId -> {
                    throw FakeVolcanoEcsClient.failure("DescribeResults", Kind.REJECTED);
                });
        }
        processMessagesSuccessfully();
        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(errorCode, onlyDeployment(buildId).getErrorCode());
        String previousName = onlyDeployment(buildId).getInvocationName();

        ecs.reset();
        artifactService.reset();
        retryBuild(buildId).andExpect(status().isOk());
        expectDownload();
        processMessagesSuccessfully();

        assertEquals("SUCCESS/1", pipelineState(buildId));
        assertEquals(1, ecs.commands().size());
        assertNotEquals(previousName, ecs.commands().getFirst().invocationName());
        assertEquals(List.of(), ecs.lookups());
        assertEquals(List.of("ivk-1"), ecs.resultQueries());
        assertEquals(errorCode, deployments(buildId).getLast().getErrorCode());
    }

    /** 所选的 SNAPSHOT 已经被覆盖：重试不会部署成别的内容，仍然以同一个错误码失败。 */
    @Test
    void failsAgainWhenTheSnapshotWasOverwritten() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        for (int attempt = 0; attempt < 2; attempt++) {
            artifactService.reset();
            artifactService.expect(
                HttpMethod.POST,
                downloadUrlPath(ARTIFACT_NAME),
                error(409, "ARTIFACT_OVERWRITTEN", "Artifact was uploaded again"));
            if (attempt > 0) {
                retryBuild(buildId).andExpect(status().isOk());
            }
            processMessagesSuccessfully();

            assertEquals("FAILURE/" + attempt, pipelineState(buildId));
            assertEquals(
                "ARTIFACT_OVERWRITTEN", deployments(buildId).getFirst().getErrorCode());
        }
        assertEquals(2, deployments(buildId).size());
        assertEquals(List.of(), ecs.commands());
    }

    /**
     * 构建已经是 FAILURE，部署记录却停在半路：正常情况下不会出现，说明命令可能还在执行。整个重试
     * 回滚，什么都不改。
     */
    @ParameterizedTest
    @ValueSource(strings = {"DISPATCHING", "INVOKED"})
    void rollsBackWhenTheLastDeploymentIsNotFinished(String phase) throws Exception {
        Long buildId =
            startDeployBuild(stage(textJob("build"), deployJob("order-service")));
        expectDownload();
        doReturn(BuildStatus.FAILURE).when(textPluginRunner).run(any());
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Failed", 3, "")));
        processMessagesSuccessfully();
        assertEquals("FAILURE/0", pipelineState(buildId));
        jdbcTemplate.update(
            "UPDATE volcano_deploy_build SET phase = ?, result = '' WHERE pipeline_build_id = ?",
            phase,
            buildId);
        Map<String, Long> before = artifactService.rowCounts();

        ServletException exception =
            assertThrows(ServletException.class, () -> retryBuild(buildId));

        assertTrue(
            exception.getMessage().contains("The previous deployment is not finished"),
            exception.getMessage());
        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(Map.of("demo-stage-0", "FAILURE/0"), stageStates(buildId));
        assertEquals(
            Map.of("build", "FAILURE/0", "order-service", "FAILURE/0"), jobStates(buildId));
        assertNothingWritten(before);
        assertEquals(List.of(), processMessages());
        assertEquals(1, ecs.commands().size());
    }

    /** 上一次执行的迟到写入，以及重新处理上一次的 Job 消息，都不影响新的记录。 */
    @Test
    void lateWritesOfThePreviousAttemptDoNotTouchTheNewRecord() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onRunCommand(
            spec -> {
                throw FakeVolcanoEcsClient.failure("RunCommand", Kind.UNKNOWN);
            });
        processMessagesSuccessfully();
        String oldMessageUUID =
            jdbcTemplate.queryForObject(
                "SELECT message_uuid FROM job_message ORDER BY id DESC LIMIT 1 OFFSET 1",
                String.class);
        retryBuild(buildId).andExpect(status().isOk());
        Long oldId = deployments(buildId).getLast().getId();
        VolcanoDeployBuildEntity current = deployments(buildId).getFirst();

        assertTrue(recordService.fillInvocationId(oldId, "ivk-late"));
        for (DeployPhase phase : List.of(DeployPhase.DISPATCHING, DeployPhase.INVOKED)) {
            DeployOutcome success = DeployOutcome.builder().result(BuildStatus.SUCCESS).build();
            assertEquals(false, recordService.finish(oldId, phase, success));
        }
        assertEquals(true, pluginBuild.updatePluginBuild(oldId, BuildStatus.FAILURE, 0));
        assertEquals(false, pluginBuild.updatePluginBuild(oldId, BuildStatus.FAILURE, 1));
        assertEquals("ivk-late", deployments(buildId).getLast().getInvocationId());
        assertEquals(current, deployments(buildId).getFirst());

        // 上一次的 Job RUNNING 消息再处理一次：尝试对不上，被拒绝。
        jdbcTemplate.update(
            "UPDATE job_message SET processing_status = 'FAILURE' WHERE message_uuid = ?",
            oldMessageUUID);
        retryJobMessage(oldMessageUUID)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.processingStatus").value("FAILURE"));
        assertEquals(current, deployments(buildId).getFirst());
        assertEquals(1, ecs.commands().size());
    }

    @Test
    void onlyOneOfTwoConcurrentRetriesSucceeds() throws Exception {
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Failed", 3, "")));
        processMessagesSuccessfully();

        CyclicBarrier start = new CyclicBarrier(2);
        Callable<PipelineRetryResponse> retry =
            () -> {
                start.await();
                return pipelineBuildService.retryPipeline(buildId);
            };
        int succeeded = 0;
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (Future<PipelineRetryResponse> future :
                executor.invokeAll(List.of(retry, retry))) {
                try {
                    assertNotNull(future.get());
                    succeeded++;
                } catch (ExecutionException exception) {
                    assertEquals(
                        PipelineRetryNotAllowedException.class, exception.getCause().getClass());
                }
            }
        }

        assertEquals(1, succeeded);
        assertEquals("RUNNING/1", pipelineState(buildId));
        assertEquals(2, deployments(buildId).size());
        retryBuild(buildId).andExpect(status().isConflict());
    }

    /** 只有 TEXT Job 的构建，重试的行为与以前相同：沿用原来的一条 Plugin 构建。 */
    @Test
    void retriesABuildThatOnlyHasTextJobs() throws Exception {
        doReturn(BuildStatus.SUCCESS)
            .doReturn(BuildStatus.FAILURE)
            .doCallRealMethod()
            .when(textPluginRunner)
            .run(any());
        Long buildId = startDeployBuild(stage(textJob("first") + "," + textJob("second")));
        processMessagesSuccessfully();
        assertEquals("FAILURE/0", pipelineState(buildId));
        Map<String, Long> before = artifactService.rowCounts();

        retryBuild(buildId).andExpect(status().isOk());
        assertRowsAdded(before, Map.of("outbox_event", 1L));
        processMessagesSuccessfully();

        assertEquals("SUCCESS/1", pipelineState(buildId));
        assertEquals(Map.of("first", "SUCCESS/0", "second", "SUCCESS/1"), jobStates(buildId));
        assertEquals(
            List.of("SUCCESS/0", "SUCCESS/1"),
            jdbcTemplate.queryForList(
                """
                SELECT CONCAT(t.text_plugin_status, '/', t.execution_attempt)
                  FROM text_plugin_build t
                  JOIN job_build j ON j.id = t.job_build_id
                  JOIN stage_build s ON s.id = j.stage_build_id
                 WHERE s.pipeline_build_id = ?
                 ORDER BY t.id
                """,
                String.class,
                buildId));
    }
}
