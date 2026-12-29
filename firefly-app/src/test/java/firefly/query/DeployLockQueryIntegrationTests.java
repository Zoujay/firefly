package firefly.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * GET /api/pipelines/{pipelineId}/deploy-locks
 *
 * <p>让 Runner 停在等待结果那一步要一直等到部署的截止时间，所以占着锁的状态直接写进库里：触发一次执行但不
 * 处理它的消息，再把部署记录改成 INVOKED、执行改成 RUNNING。数据库由几个测试类共用，每个测试用自己的实例
 * ID，别的测试留下的部署记录碰不到它。
 */
class DeployLockQueryIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    private static final List<String> LOCK_FIELDS =
        List.of(
            "jobId",
            "jobName",
            "instanceId",
            "appName",
            "pipelineBuildId",
            "pipelineId",
            "holderJobBuildId",
            "holderJobName",
            "phase",
            "dispatchStartedAt");

    private static final LocalDateTime DISPATCHED =
        LocalDateTime.parse("2026-12-23T03:00:00.123456");

    @Autowired
    private ObjectMapper objectMapper;

    /** 这个测试用的实例。 */
    private String instanceId;

    @BeforeEach
    void useAnInstanceOfThisTest() {
        instanceId = "i-lock" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    /**
     * 另一条流水线的执行正在部署同一个实例上的同一个应用：看得到这把锁，字段齐全。它自己也看得到；换一个应用
     * 看不到；部署结束或者执行结束之后都看不到。DISPATCHING 也算占着。
     */
    @Test
    void aRunningDeploymentOfTheSameAppHoldsTheLock() throws Exception {
        Long holderPipeline = deployPipeline("deploy-holder", "order-service");
        Long holderBuild = holdTheLock(holderPipeline);
        Long holderJobBuild =
            jdbcTemplate.queryForObject(
                "SELECT job_build_id FROM volcano_deploy_build WHERE pipeline_build_id = ?",
                Long.class,
                holderBuild);
        Long waitingPipeline = deployPipeline("deploy-waiting", "order-service");
        Long otherApp = deployPipeline("deploy-billing", "billing");

        JsonNode locks = locksOf(waitingPipeline);

        assertEquals(1, locks.size());
        JsonNode lock = locks.path(0);
        assertEquals(LOCK_FIELDS, fieldNames(lock));
        assertEquals(
            objectMapper.readTree(
                """
                {
                  "jobId": %d,
                  "jobName": "deploy-waiting",
                  "instanceId": "%s",
                  "appName": "order-service",
                  "pipelineBuildId": %d,
                  "pipelineId": %d,
                  "holderJobBuildId": %d,
                  "holderJobName": "deploy-holder",
                  "phase": "INVOKED",
                  "dispatchStartedAt": "2026-12-23T03:00:00.123456Z"
                }
                """
                    .formatted(
                        jobIdOf(waitingPipeline, "deploy-waiting"),
                        instanceId,
                        holderBuild,
                        holderPipeline,
                        holderJobBuild)),
            lock);

        // 占着锁的那条流水线自己也看得到。
        JsonNode own = locksOf(holderPipeline);
        assertEquals(1, own.size());
        assertEquals(jobIdOf(holderPipeline, "deploy-holder"), own.path(0).path("jobId").asLong());
        assertEquals(holderBuild, own.path(0).path("pipelineBuildId").asLong());

        assertEquals(0, locksOf(otherApp).size());

        setPhase(holderBuild, "DISPATCHING");
        assertEquals("DISPATCHING", locksOf(waitingPipeline).path(0).path("phase").asText());

        setPhase(holderBuild, "FINISHED");
        assertEquals(0, locksOf(waitingPipeline).size());

        setPhase(holderBuild, "INVOKED");
        assertEquals(1, locksOf(waitingPipeline).size());
        setPipelineStatus(holderBuild, "SUCCESS");
        assertEquals(0, locksOf(waitingPipeline).size());
    }

    /** 两次执行占着同一个应用，这条流水线有两个部署 Job：每一对一项，占着它的执行新的在前，再按 Job。 */
    @Test
    void listsTheNewestHolderFirst() throws Exception {
        Long holderPipeline = deployPipeline("deploy-holder", "order-service");
        Long olderBuild = holdTheLock(holderPipeline);
        Long newerBuild = holdTheLock(holderPipeline);
        String waitingUUID =
            createDeployPipelineForUuid(
                stage(
                    deployJob("deploy-first", pluginRawOn("order-service")),
                    deployJob("deploy-second", pluginRawOn("order-service"))));
        Long waitingPipeline =
            pipelineConfigDao.getPipelineConfigByPipelineUUID(waitingUUID).getId();
        long first = jobIdOf(waitingPipeline, "deploy-first");
        long second = jobIdOf(waitingPipeline, "deploy-second");

        List<String> pairs = new ArrayList<>();
        for (JsonNode lock : locksOf(waitingPipeline)) {
            pairs.add(lock.path("pipelineBuildId").asLong() + "/" + lock.path("jobId").asLong());
        }

        assertEquals(
            List.of(
                newerBuild + "/" + first,
                newerBuild + "/" + second,
                olderBuild + "/" + first,
                olderBuild + "/" + second),
            pairs);
        for (Long build : List.of(olderBuild, newerBuild)) {
            setPipelineStatus(build, "SUCCESS");
        }
    }

    /** 没有部署 Job 的流水线不会被占着。 */
    @Test
    void aPipelineWithoutDeployJobsHoldsNoLock() throws Exception {
        Long holderBuild = holdTheLock(deployPipeline("deploy-holder", "order-service"));
        Long textOnly = createArtifactPipeline(null);

        assertEquals(0, locksOf(textOnly).size());
        setPipelineStatus(holderBuild, "SUCCESS");
    }

    @Test
    void answersNotFoundForAnUnknownPipeline() throws Exception {
        ResultActions result =
            mockMvc.perform(get("/api/pipelines/{id}/deploy-locks", Long.MAX_VALUE));

        expectError(result, 404, "PIPELINE_NOT_FOUND");
        result.andExpect(
            jsonPath("$.message").value("Pipeline was not found: " + Long.MAX_VALUE));
        mockMvc
            .perform(get("/api/pipelines/abc/deploy-locks"))
            .andExpect(status().isBadRequest());
    }

    /** 一条只有一个部署 Job 的流水线，部署到这个测试的实例上，返回流水线 ID。 */
    private Long deployPipeline(String jobName, String appName) throws Exception {
        String pipelineUUID =
            createDeployPipelineForUuid(stage(deployJob(jobName, pluginRawOn(appName))));
        return pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
    }

    /** 触发一次执行，不处理它的消息，直接改成正在部署的样子：部署记录 INVOKED，执行 RUNNING。 */
    private Long holdTheLock(Long pipelineId) throws Exception {
        Long pipelineBuildId = triggerBuild(pipelineId, UPLOAD_NAME, selectedJson());
        jdbcTemplate.update(
            """
            UPDATE volcano_deploy_build SET phase = 'INVOKED', dispatch_started_at = ?
             WHERE pipeline_build_id = ?
            """,
            DISPATCHED,
            pipelineBuildId);
        setPipelineStatus(pipelineBuildId, "RUNNING");
        return pipelineBuildId;
    }

    private void setPhase(Long pipelineBuildId, String phase) {
        jdbcTemplate.update(
            "UPDATE volcano_deploy_build SET phase = ? WHERE pipeline_build_id = ?",
            phase,
            pipelineBuildId);
    }

    private void setPipelineStatus(Long pipelineBuildId, String status) {
        jdbcTemplate.update(
            "UPDATE pipeline_build SET pipeline_status = ? WHERE id = ?", status, pipelineBuildId);
    }

    private String pluginRawOn(String appName) {
        return """
            {
              "instanceId": "%s",
              "appName": "%s",
              "deployScript": "systemctl restart %s\\n",
              "timeoutSeconds": 60
            }
            """
            .formatted(instanceId, appName, appName);
    }

    private long jobIdOf(Long pipelineId, String jobName) {
        return jdbcTemplate.queryForObject(
            """
            SELECT j.id FROM job_config j JOIN stage_config s ON s.id = j.stage_id
             WHERE s.pipeline_id = ? AND j.job_name = ?
            """,
            Long.class,
            pipelineId,
            jobName);
    }

    private JsonNode locksOf(Long pipelineId) throws Exception {
        JsonNode locks =
            objectMapper.readTree(
                mockMvc
                    .perform(get("/api/pipelines/{id}/deploy-locks", pipelineId))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(StandardCharsets.UTF_8));
        assertTrue(locks.isArray(), locks.toString());
        return locks;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
