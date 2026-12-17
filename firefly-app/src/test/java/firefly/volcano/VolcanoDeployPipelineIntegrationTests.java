package firefly.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.constant.BuildStatus;
import firefly.volcano.client.CloudAssistantStatus;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 创建含部署 Job 的流水线，以及执行时的建单：配置的校验都在创建事务之前完成，任何一步不通过都不
 * 留下流水线。
 */
class VolcanoDeployPipelineIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    @Autowired
    private VolcanoProperties volcanoProperties;

    @AfterEach
    void allowEveryInstance() {
        volcanoProperties.getDeploy().setAllowedInstanceIds(List.of());
    }

    @Test
    void createsAPipelineWithADeployJob() throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();
        Map<String, Long> whileChecking = new HashMap<>();
        ecs.onStatus(
            instanceId -> {
                whileChecking.putAll(artifactService.rowCounts());
                return online();
            });

        create(pipelineUUID, "ARTIFACT", stage(textJob("build"), deployJob("order-service")))
            .andExpect(status().isOk())
            .andExpect(content().string(pipelineUUID));

        // 查询实例时还什么都没有写；FakeVolcanoEcsClient 同时保证了那一刻没有事务。
        assertEquals(List.of(INSTANCE_ID), ecs.statusQueries());
        assertEquals(before, whileChecking);
        assertRowsAdded(
            before,
            Map.of(
                "pipeline_config", 1L,
                "stage_config", 1L,
                "job_config", 2L,
                "job_relation", 2L,
                "text_plugin_config", 1L,
                "volcano_deploy_config", 1L,
                "artifact_trigger_config", 1L));
    }

    /** pluginRaw 里是补上默认值之后的配置，不是请求的原文。 */
    @Test
    void returnsTheDeployConfigWithThePipeline() throws Exception {
        String pipelineUUID =
            createDeployPipelineForUuid(
                stage(
                    deployJob(
                        "deploy",
                        "{\"instanceId\": \"" + INSTANCE_ID + "\", \"appName\": \"order-service\","
                            + " \"deployScript\": \"echo 'a'\\r\\necho b\"}")));

        mockMvc
            .perform(get("/pipeline").param("uuid", pipelineUUID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.stageConfigs[0].jobs[0][0].name").value("deploy"))
            .andExpect(
                jsonPath("$.stageConfigs[0].jobs[0][0].pluginType").value("VOLCANO_DEPLOY"))
            .andExpect(
                jsonPath("$.stageConfigs[0].jobs[0][0].pluginRaw.instanceId").value(INSTANCE_ID))
            .andExpect(
                jsonPath("$.stageConfigs[0].jobs[0][0].pluginRaw.appName").value("order-service"))
            .andExpect(
                jsonPath("$.stageConfigs[0].jobs[0][0].pluginRaw.deployScript")
                    .value("echo 'a'\necho b"))
            .andExpect(jsonPath("$.stageConfigs[0].jobs[0][0].pluginRaw.runAs").value("root"))
            .andExpect(
                jsonPath("$.stageConfigs[0].jobs[0][0].pluginRaw.timeoutSeconds").value(300))
            .andExpect(jsonPath("$.stageConfigs[0].jobs[0][0].pluginRaw.jobConfigID").exists());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "null",
            "\"text\"",
            "[]",
            "{}",
            "{\"instanceId\": \"i-a\", \"appName\": \"..\", \"deployScript\": \"echo\"}",
            "{\"instanceId\": \"host\", \"appName\": \"a\", \"deployScript\": \"echo\"}",
            "{\"instanceId\": \"i-a\", \"appName\": \"a\", \"deployScript\": \" \"}",
            "{\"instanceId\": \"i-a\", \"appName\": \"a\", \"deployScript\": \"echo\","
                + " \"accessKeyId\": \"x\"}"
        })
    void rejectsAnInvalidDeployConfig(String pluginRaw) throws Exception {
        Map<String, Long> before = artifactService.rowCounts();

        expectError(
            create(uuid64(), "ARTIFACT", stage(deployJob("deploy", pluginRaw))),
            400,
            "VOLCANO_DEPLOY_CONFIG_INVALID");

        assertNothingWritten(before);
        assertEquals(List.of(), ecs.statusQueries());
    }

    /** 请求里没有 pluginRaw：请求体的校验到不了 Job 这一层，由插件自己拒绝。 */
    @Test
    void rejectsAMissingDeployConfig() throws Exception {
        Map<String, Long> before = artifactService.rowCounts();
        String job =
            "{\"uuid\": \"" + uuid64() + "\", \"name\": \"deploy\","
                + " \"pluginType\": \"VOLCANO_DEPLOY\"}";

        expectError(
            create(uuid64(), "ARTIFACT", stage(job)), 400, "VOLCANO_DEPLOY_CONFIG_INVALID");

        assertNothingWritten(before);
    }

    @Test
    void rejectsAnotherTriggerOrigin() throws Exception {
        Map<String, Long> before = artifactService.rowCounts();

        expectError(
            createPipeline(
                deployPipelineBody(
                    uuid64(),
                    "VOLCANO",
                    "{\"ak\": \"test-ak\", \"sk\": \"test-sk\"}",
                    stage(deployJob("deploy")))),
            400,
            "VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID");

        assertNothingWritten(before);
    }

    @Test
    void rejectsAnInstanceThatIsNotAllowed() throws Exception {
        volcanoProperties.getDeploy().setAllowedInstanceIds(List.of("i-other"));

        assertRejected(400, "VOLCANO_INSTANCE_NOT_ALLOWED");
        assertEquals(List.of(), ecs.statusQueries());
    }

    @Test
    void rejectsAnUnknownInstance() throws Exception {
        ecs.onStatus(instanceId -> Optional.empty());

        assertRejected(400, "VOLCANO_INSTANCE_NOT_FOUND")
            .andExpect(
                jsonPath("$.message")
                    .value("Instance was not found in region cn-beijing: " + INSTANCE_ID));
    }

    @ParameterizedTest
    @CsvSource({
        "Windows, Running, 400, VOLCANO_INSTANCE_NOT_SUPPORTED",
        "Linux, Offline, 409, VOLCANO_AGENT_NOT_RUNNING"
    })
    void rejectsAnInstanceThatCannotBeDeployedTo(
        String osType, String agentStatus, int status, String code) throws Exception {
        ecs.onStatus(
            instanceId ->
                Optional.of(
                    new CloudAssistantStatus(instanceId, osType, agentStatus, "1.0.0", "")));

        assertRejected(status, code);
    }

    @Test
    void rejectsWhenVolcanoCannotBeAsked() throws Exception {
        ecs.onStatus(
            instanceId -> {
                throw FakeVolcanoEcsClient.failure("DescribeCloudAssistantStatus", Kind.UNKNOWN);
            });

        assertRejected(502, "VOLCANO_API_FAILED");
    }

    /** 前面的 Job 都通过了，最后一个不通过：仍然什么都不留下。 */
    @Test
    void rejectsThePipelineWhenOneOfItsJobsIsInvalid() throws Exception {
        Map<String, Long> before = artifactService.rowCounts();

        expectError(
            create(
                uuid64(),
                "ARTIFACT",
                stage(textJob("build") + "," + deployJob("first")),
                stage(deployJob("second", "{}"))),
            400,
            "VOLCANO_DEPLOY_CONFIG_INVALID");

        assertNothingWritten(before);
        assertEquals(List.of(INSTANCE_ID), ecs.statusQueries());
    }

    /** 建单时每个部署 Job 得到一条 PENDING 的部署记录，带着构建 ID；还没有联系云助手。 */
    @Test
    void aBuildHasAPendingRecordForEveryDeployJob() throws Exception {
        Long buildId =
            startDeployBuild(
                stage(textJob("build") + "," + deployJob("order-service")),
                stage(deployJob("billing")));

        List<VolcanoDeployBuildEntity> deployments = deployments(buildId);
        assertEquals(2, deployments.size());
        for (VolcanoDeployBuildEntity deployment : deployments) {
            assertEquals(buildId, deployment.getPipelineBuildId());
            assertEquals(BuildStatus.PENDING, deployment.getStatus());
            assertEquals(DeployPhase.PENDING, deployment.getPhase());
            assertEquals(0, deployment.getExecutionAttempt());
            assertEquals("", deployment.getResult());
            assertNull(deployment.getInvocationName());
            assertNull(deployment.getDispatchStartedAt());
            assertNotNull(deployment.getCreatedAt());
            assertEquals(
                List.of("PENDING"),
                jdbcTemplate.queryForList(
                    "SELECT job_status FROM job_build WHERE id = ?",
                    String.class,
                    deployment.getJobBuildId()));
        }
        assertEquals(List.of(), ecs.commands());
    }

    private ResultActions assertRejected(int status, String code) throws Exception {
        Map<String, Long> before = artifactService.rowCounts();
        ResultActions result = create(uuid64(), "ARTIFACT", stage(deployJob("order-service")));
        expectError(result, status, code);
        assertNothingWritten(before);
        return result;
    }

    private ResultActions create(String pipelineUUID, String triggerOrigin, String... stages)
        throws Exception {
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));
        return createPipeline(
            deployPipelineBody(
                pipelineUUID, triggerOrigin, originInfo(REPOSITORY_ID, UPLOAD_NAME), stages));
    }

    private static Optional<CloudAssistantStatus> online() {
        return Optional.of(new CloudAssistantStatus(INSTANCE_ID, "Linux", "Running", "1.0.0", ""));
    }
}
