package firefly.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Limit;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * GET /pipeline-builds、GET /pipeline-builds/{pipelineBuildID} 和 GET /pipeline-builds/stats
 *
 * <p>数据库由几个测试类共用，所以列表的断言都限定在测试自己建的流水线、制品名上，统计比较的是前后的差。
 */
class PipelineBuildQueryIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    private static final List<String> PAGE_FIELDS =
        List.of("items", "page", "size", "total", "statusCounts");

    private static final List<String> STATUSES =
        List.of("RUNNING", "PENDING", "SUCCESS", "FAILURE");

    private static final List<String> BUILD_FIELDS =
        List.of(
            "id",
            "pipelineId",
            "pipelineName",
            "triggerOrigin",
            "status",
            "executionAttempt",
            "triggerKind",
            "createdAt",
            "startedAt",
            "finishedAt",
            "artifact",
            "github");

    private static final List<String> ARTIFACT_FIELDS =
        List.of(
            "repositoryId",
            "repositoryName",
            "artifactName",
            "uploadName",
            "version",
            "snapshot",
            "sizeBytes",
            "sha256");

    private static final List<String> GITHUB_FIELDS =
        List.of("eventType", "action", "sourceBranch", "targetBranch", "headSha");

    private static final List<String> STAGE_FIELDS =
        List.of(
            "stageId",
            "stageBuildId",
            "name",
            "stageOrder",
            "status",
            "executionAttempt",
            "startedAt",
            "finishedAt",
            "chains");

    private static final List<String> JOB_FIELDS =
        List.of(
            "jobId",
            "jobBuildId",
            "name",
            "pluginType",
            "status",
            "executionAttempt",
            "startedAt",
            "finishedAt");

    private static final List<String> DEPLOYMENT_FIELDS =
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
            "timeoutSeconds");

    private static final ZoneOffset BEIJING = ZoneOffset.ofHours(8);

    @Autowired
    private ObjectMapper objectMapper;

    /** 一条流水线的四次执行，各是一个状态。SUCCESS 的那一次真的跑完了，其余三次的状态是直接写进去的。 */
    private record FourBuilds(
        Long pipelineId, Long success, Long failure, Long running, Long pending) {

        List<Long> newestFirst() {
            return List.of(pending, running, failure, success);
        }
    }

    // ---- GET /pipeline-builds ----

    /** 新的在前，带着四个状态的数量；不加条件时是全部执行。 */
    @Test
    void listsTheBuildsNewestFirstWithTheirStatusCounts() throws Exception {
        FourBuilds builds = fourBuilds();

        JsonNode page = list("pipelineId", builds.pipelineId().toString());

        assertEquals(PAGE_FIELDS, fieldNames(page));
        assertEquals(builds.newestFirst(), ids(page));
        assertEquals(1, page.path("page").asInt());
        assertEquals(20, page.path("size").asInt());
        assertEquals(4, page.path("total").asLong());
        assertEquals(STATUSES, fieldNames(page.path("statusCounts")));
        assertEquals(counts(1, 1, 1, 1), statusCounts(page));
        JsonNode succeeded = page.path("items").path(3);
        assertEquals(BUILD_FIELDS, fieldNames(succeeded));
        assertEquals("SUCCESS", succeeded.path("status").asText());
        Instant createdAt = Instant.parse(succeeded.path("createdAt").asText());
        Instant startedAt = Instant.parse(succeeded.path("startedAt").asText());
        Instant finishedAt = Instant.parse(succeeded.path("finishedAt").asText());
        assertFalse(startedAt.isBefore(createdAt));
        assertFalse(finishedAt.isBefore(startedAt));
        JsonNode pending = page.path("items").path(0);
        assertTrue(pending.path("startedAt").isNull());
        assertTrue(pending.path("finishedAt").isNull());

        JsonNode all = list("size", "1");
        long everyBuild =
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pipeline_build", Long.class);
        assertEquals(List.of(builds.pending()), ids(all));
        assertEquals(everyBuild, all.path("total").asLong());
        assertEquals(
            everyBuild, statusCounts(all).values().stream().mapToLong(Long::longValue).sum());
    }

    /** status 可以是一个或几个状态；状态计数不受它的影响，total 是所选状态的和。空值不算条件。 */
    @Test
    void filtersByStatus() throws Exception {
        FourBuilds builds = fourBuilds();
        String pipelineId = builds.pipelineId().toString();

        JsonNode failed = list("pipelineId", pipelineId, "status", "FAILURE");
        assertEquals(List.of(builds.failure()), ids(failed));
        assertEquals(1, failed.path("total").asLong());
        assertEquals(counts(1, 1, 1, 1), statusCounts(failed));

        JsonNode live = list("pipelineId", pipelineId, "status", "RUNNING,PENDING");
        assertEquals(List.of(builds.pending(), builds.running()), ids(live));
        assertEquals(2, live.path("total").asLong());
        assertEquals(counts(1, 1, 1, 1), statusCounts(live));
        JsonNode repeated =
            getJson(
                get("/pipeline-builds")
                    .param("pipelineId", pipelineId)
                    .param("status", "RUNNING", "PENDING"));
        assertEquals(ids(live), ids(repeated));

        for (String empty : List.of("", ",")) {
            JsonNode all = list("pipelineId", pipelineId, "status", empty);
            assertEquals(builds.newestFirst(), ids(all), "status=" + empty);
            assertEquals(4, all.path("total").asLong(), "status=" + empty);
        }

        JsonNode pastTheEnd =
            list("pipelineId", pipelineId, "status", "SUCCESS", "size", "1", "page", "2");
        assertEquals(List.of(), ids(pastTheEnd));
        assertEquals(1, pastTheEnd.path("total").asLong());

        mockMvc
            .perform(get("/pipeline-builds").param("status", "CANCELED"))
            .andExpect(status().isBadRequest());
    }

    /** 页码超出范围时没有执行，total 照样是总数；页码再大也不出错。 */
    @Test
    void pagesThroughTheBuilds() throws Exception {
        FourBuilds builds = fourBuilds();
        String pipelineId = builds.pipelineId().toString();

        JsonNode second = list("pipelineId", pipelineId, "size", "2", "page", "2");
        assertEquals(List.of(builds.failure(), builds.success()), ids(second));
        assertEquals(2, second.path("page").asInt());
        assertEquals(2, second.path("size").asInt());
        assertEquals(4, second.path("total").asLong());

        for (String page : List.of("3", String.valueOf(Integer.MAX_VALUE))) {
            JsonNode pastTheEnd = list("pipelineId", pipelineId, "size", "2", "page", page);
            assertEquals(List.of(), ids(pastTheEnd), page);
            assertEquals(4, pastTheEnd.path("total").asLong(), page);
            assertEquals(counts(1, 1, 1, 1), statusCounts(pastTheEnd), page);
        }
    }

    /** 不存在的流水线没有执行，不是 404；参数格式和范围不对时是 400。 */
    @Test
    void anUnknownPipelineHasNoBuilds() throws Exception {
        JsonNode none = list("pipelineId", String.valueOf(Long.MAX_VALUE));

        assertEquals(List.of(), ids(none));
        assertEquals(0, none.path("total").asLong());
        assertEquals(STATUSES, fieldNames(none.path("statusCounts")));
        assertEquals(counts(0, 0, 0, 0), statusCounts(none));

        for (String[] parameter :
            List.of(
                new String[] {"pipelineId", "abc"},
                new String[] {"size", "101"},
                new String[] {"size", "0"},
                new String[] {"page", "0"})) {
            mockMvc
                .perform(get("/pipeline-builds").param(parameter[0], parameter[1]))
                .andExpect(status().isBadRequest());
        }
    }

    /**
     * 两个制品、两条流水线：按制品筛选得到用过它的执行，跨流水线，新的在前，可以再加流水线和状态条件。别的
     * 制品库、大小写不同的名称和不可能存在的名称都没有执行。
     */
    @Test
    void filtersByTheArtifactThatWasUsed() throws Exception {
        String artifactX = uniqueArtifactName("query-x");
        String artifactY = uniqueArtifactName("query-y");
        Long first = createArtifactPipeline(null);
        Long second = createArtifactPipeline(null);
        Long x1 = triggerBuild(first, null, artifact(artifactX));
        Long y1 = triggerBuild(first, null, artifact(artifactY));
        Long x2 = triggerBuild(second, null, artifact(artifactX));
        Long x3 = triggerBuild(first, null, artifact(artifactX));
        setStatus(x1, "SUCCESS");

        JsonNode usedX = list("repositoryId", REPOSITORY_ID, "artifactName", artifactX);
        assertEquals(List.of(x3, x2, x1), ids(usedX));
        assertEquals(3, usedX.path("total").asLong());
        assertEquals(counts(0, 2, 1, 0), statusCounts(usedX));
        // 上限在查询里生效：只返回用过这个制品的最近几次执行，新的在前。接口用的上限是 1000，见
        // PipelineBuildQueryServiceTests。
        assertEquals(
            List.of(x3, x2),
            artifactTriggerDao.findPipelineBuildIdsByArtifact(
                REPOSITORY_ID, artifactX, Limit.of(2)));

        JsonNode usedY = list("repositoryId", REPOSITORY_ID, "artifactName", artifactY);
        assertEquals(List.of(y1), ids(usedY));

        JsonNode inSecond =
            list(
                "repositoryId", REPOSITORY_ID,
                "artifactName", artifactX,
                "pipelineId", second.toString());
        assertEquals(List.of(x2), ids(inSecond));
        assertEquals(counts(0, 1, 0, 0), statusCounts(inSecond));

        JsonNode succeeded =
            list("repositoryId", REPOSITORY_ID, "artifactName", artifactX, "status", "SUCCESS");
        assertEquals(List.of(x1), ids(succeeded));
        assertEquals(1, succeeded.path("total").asLong());
        assertEquals(counts(0, 2, 1, 0), statusCounts(succeeded));

        JsonNode pendingInFirst =
            list(
                "repositoryId", REPOSITORY_ID,
                "artifactName", artifactX,
                "pipelineId", first.toString(),
                "status", "PENDING");
        assertEquals(List.of(x3), ids(pendingInFirst));

        for (String[] nothing :
            List.of(
                new String[] {"6f1b0c2e-7a3d-4e5f-8a9b-0c1d2e3f4a5b", artifactX},
                new String[] {REPOSITORY_ID, artifactX.toUpperCase()},
                new String[] {REPOSITORY_ID, "é" + artifactX},
                new String[] {REPOSITORY_ID, "../" + artifactX},
                new String[] {"not a repository id", artifactX})) {
            JsonNode none = list("repositoryId", nothing[0], "artifactName", nothing[1]);
            assertEquals(List.of(), ids(none), nothing[1]);
            assertEquals(0, none.path("total").asLong(), nothing[1]);
            assertEquals(counts(0, 0, 0, 0), statusCounts(none), nothing[1]);
        }
    }

    /** 制品库和制品名要一起给；空白等于没有给。 */
    @Test
    void requiresTheRepositoryAndTheArtifactTogether() throws Exception {
        for (String[] query :
            List.of(
                new String[] {"repositoryId", REPOSITORY_ID},
                new String[] {"artifactName", "order-service-1.8.2.jar"},
                new String[] {"repositoryId", " ", "artifactName", "order-service-1.8.2.jar"},
                new String[] {"repositoryId", REPOSITORY_ID, "artifactName", ""})) {
            ResultActions result = mockMvc.perform(request(query));

            expectError(result, 400, "PIPELINE_QUERY_INVALID");
            result.andExpect(
                jsonPath("$.message")
                    .value("repositoryId and artifactName must be given together"));
        }

        JsonNode noArtifactFilter =
            list(
                "pipelineId", String.valueOf(Long.MAX_VALUE),
                "repositoryId", "",
                "artifactName", " ");
        assertEquals(0, noArtifactFilter.path("total").asLong());
    }

    /**
     * 每种触发方式带着的信息：ARTIFACT 是制品快照，VOLCANO 什么都没有，GitHub Webhook 是事件，手动执行
     * GitHub 流水线没有事件。GitHub 的那两次执行连同流水线直接写进库里，这里没有 GitHub。
     */
    @Test
    void describesHowEachBuildWasTriggered() throws Exception {
        String snapshotName = uniqueArtifactName("query-snapshot");
        Long artifactPipeline = createArtifactPipeline(null);
        triggerBuild(
            artifactPipeline,
            null,
            selectedJson(
                snapshotName, "query-snapshot", "2.0.0-SNAPSHOT", "jar", true, 4096L, SHA256));

        JsonNode artifactBuild = onlyBuildOf(artifactPipeline);
        assertEquals("ARTIFACT", artifactBuild.path("triggerOrigin").asText());
        assertEquals("MANUAL", artifactBuild.path("triggerKind").asText());
        assertEquals("demo-pipeline", artifactBuild.path("pipelineName").asText());
        assertEquals(ARTIFACT_FIELDS, fieldNames(artifactBuild.path("artifact")));
        assertEquals(
            objectMapper.readTree(
                """
                {
                  "repositoryId": "%s",
                  "repositoryName": "demo",
                  "artifactName": "%s",
                  "uploadName": "query-snapshot",
                  "version": "2.0.0-SNAPSHOT",
                  "snapshot": true,
                  "sizeBytes": 4096,
                  "sha256": "%s"
                }
                """
                    .formatted(REPOSITORY_ID, snapshotName, SHA256)),
            artifactBuild.path("artifact"));
        assertTrue(artifactBuild.path("github").isNull());

        Long volcanoPipeline = createVolcanoPipeline();
        trigger(volcanoPipeline, "VOLCANO", null).andExpect(status().isOk());
        JsonNode volcanoBuild = onlyBuildOf(volcanoPipeline);
        assertEquals("VOLCANO", volcanoBuild.path("triggerOrigin").asText());
        assertEquals("MANUAL", volcanoBuild.path("triggerKind").asText());
        assertTrue(volcanoBuild.path("artifact").isNull());
        assertTrue(volcanoBuild.path("github").isNull());
        assertFalse(volcanoBuild.path("createdAt").isNull());

        Long githubPipeline = insertGithubPipeline();
        Long webhookBuild = insertGithubBuild(githubPipeline, "delivery-" + UUID.randomUUID());
        Long manualBuild = insertGithubBuild(githubPipeline, null);
        JsonNode githubBuilds = list("pipelineId", githubPipeline.toString());
        assertEquals(List.of(manualBuild, webhookBuild), ids(githubBuilds));
        JsonNode manual = githubBuilds.path("items").path(0);
        assertEquals("GITHUB", manual.path("triggerOrigin").asText());
        assertEquals("MANUAL", manual.path("triggerKind").asText());
        assertTrue(manual.path("github").isNull());
        assertTrue(manual.path("artifact").isNull());
        JsonNode webhook = githubBuilds.path("items").path(1);
        assertEquals("WEBHOOK", webhook.path("triggerKind").asText());
        assertEquals(GITHUB_FIELDS, fieldNames(webhook.path("github")));
        assertEquals(
            objectMapper.readTree(
                """
                {
                  "eventType": "pull_request",
                  "action": "opened",
                  "sourceBranch": "feature/query",
                  "targetBranch": "main",
                  "headSha": "0123456789abcdef0123456789abcdef01234567"
                }
                """),
            webhook.path("github"));
        assertTrue(webhook.path("artifact").isNull());
    }

    // ---- GET /pipeline-builds/{pipelineBuildID} ----

    /**
     * 部署失败、重试、再成功：每一次详情里的 Stage 和 Job 都与库里的一致，Job 链与流水线详情的相同，部署记录与
     * 部署结果接口的相同并带着超时。已经成功的 Stage 保留第一轮的尝试。
     */
    @Test
    void returnsABuildWithItsStagesJobsAndDeployments() throws Exception {
        String pipelineUUID =
            createDeployPipelineForUuid(
                stage(textJob("build")),
                stage(deployJob("order-service") + "," + textJob("verify"), textJob("notify")));
        Long pipelineId = pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
        JsonNode pipeline = getJson(get("/api/pipelines/{id}", pipelineId));
        Long buildId = triggerBuild(pipelineId, UPLOAD_NAME, selectedJson());
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Failed", 3, "boom\n")));
        processMessagesSuccessfully();

        JsonNode failed = getJson(get("/pipeline-builds/{id}", buildId));

        List<String> detailFields = new ArrayList<>(BUILD_FIELDS);
        detailFields.addAll(List.of("stages", "deployments"));
        assertEquals(detailFields, fieldNames(failed));
        JsonNode listed = list("pipelineId", pipelineId.toString()).path("items").path(0);
        for (String field : BUILD_FIELDS) {
            assertEquals(listed.path(field), failed.path(field), field);
        }
        assertEquals("FAILURE", failed.path("status").asText());
        assertEquals(0, failed.path("executionAttempt").asInt());
        assertStagesMatchTheDatabase(buildId, failed, pipeline);
        assertEquals(deploymentsOf(buildId), failed.path("deployments"));
        JsonNode deployment = failed.path("deployments").path(0);
        assertEquals(DEPLOYMENT_FIELDS, fieldNames(deployment));
        assertEquals("order-service", deployment.path("jobName").asText());
        assertEquals("FAILURE", deployment.path("result").asText());
        assertEquals(60, deployment.path("timeoutSeconds").asInt());

        retryBuild(buildId).andExpect(status().isOk());
        artifactService.reset();
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "ok\n")));
        processMessagesSuccessfully();

        JsonNode succeeded = getJson(get("/pipeline-builds/{id}", buildId));

        assertEquals("SUCCESS", succeeded.path("status").asText());
        assertEquals(1, succeeded.path("executionAttempt").asInt());
        assertStagesMatchTheDatabase(buildId, succeeded, pipeline);
        assertEquals(0, succeeded.path("stages").path(0).path("executionAttempt").asInt());
        assertEquals(1, succeeded.path("stages").path(1).path("executionAttempt").asInt());
        List<String> attempts = new ArrayList<>();
        for (JsonNode each : succeeded.path("deployments")) {
            attempts.add(
                each.path("jobName").asText()
                    + "/" + each.path("executionAttempt").asInt()
                    + "/" + each.path("result").asText()
                    + "/" + each.path("timeoutSeconds").asInt());
        }
        assertEquals(
            List.of("order-service/1/SUCCESS/60", "order-service/0/FAILURE/60"), attempts);
        assertEquals(deploymentsOf(buildId), succeeded.path("deployments"));
    }

    /** 没有部署 Job 的执行：deployments 是空数组，不是 404。还没有开始的 Stage 和 Job 没有时间。 */
    @Test
    void aBuildWithoutDeployJobsHasNoDeployments() throws Exception {
        Long pipelineId = createArtifactPipeline(null);
        Long buildId = triggerBuild(pipelineId, null, selectedJson());

        JsonNode detail = getJson(get("/pipeline-builds/{id}", buildId));

        assertEquals("PENDING", detail.path("status").asText());
        assertTrue(detail.path("deployments").isArray());
        assertEquals(0, detail.path("deployments").size());
        assertEquals(1, detail.path("stages").size());
        JsonNode stage = detail.path("stages").path(0);
        assertEquals("demo-stage-one", stage.path("name").asText());
        assertEquals(0, stage.path("stageOrder").asInt());
        assertEquals("PENDING", stage.path("status").asText());
        assertTrue(stage.path("startedAt").isNull());
        assertTrue(stage.path("finishedAt").isNull());
        assertEquals(1, stage.path("chains").size());
        assertEquals(1, stage.path("chains").path(0).size());
        JsonNode job = stage.path("chains").path(0).path(0);
        assertEquals(JOB_FIELDS, fieldNames(job));
        assertEquals("demo-job-one", job.path("name").asText());
        assertEquals("TEXT", job.path("pluginType").asText());
        assertEquals("PENDING", job.path("status").asText());
        assertTrue(job.path("startedAt").isNull());
        assertTrue(job.path("finishedAt").isNull());
    }

    @Test
    void answersNotFoundForAnUnknownBuild() throws Exception {
        ResultActions result = mockMvc.perform(get("/pipeline-builds/{id}", Long.MAX_VALUE));

        expectError(result, 404, "PIPELINE_BUILD_NOT_FOUND");
        result.andExpect(
            jsonPath("$.message").value("Pipeline build was not found: " + Long.MAX_VALUE));
        mockMvc.perform(get("/pipeline-builds/abc")).andExpect(status().isBadRequest());
    }

    // ---- GET /pipeline-builds/stats ----

    /**
     * 按北京时间分天：两次执行的触发时间改成 d − 2 零点前一秒和零点整（d 是今天），它们分别算在 d − 3 和
     * d − 2，用的是现在的状态。触发时间是 NULL 的执行不计数。
     */
    @Test
    void countsTheBuildsOfEachLocalDayUnderTheirCurrentStatus() throws Exception {
        Long pipelineId = createArtifactPipeline(null);
        Long beforeMidnight = triggerBuild(pipelineId, null, selectedJson());
        Long atMidnight = triggerBuild(pipelineId, null, selectedJson());
        Long withoutTime = triggerBuild(pipelineId, null, selectedJson());
        LocalDate today = LocalDate.ofInstant(Instant.now(), BEIJING);
        LocalDateTime midnight = utc(today.minusDays(2).atStartOfDay().toInstant(BEIJING));
        String dayBefore = today.minusDays(3).toString();
        String dayOf = today.minusDays(2).toString();

        JsonNode before = stats("7", "480");
        assertEquals(List.of("utcOffsetMinutes", "days"), fieldNames(before));
        assertEquals(480, before.path("utcOffsetMinutes").asInt());
        assertEquals(7, before.path("days").size());
        assertEquals(
            List.of("date", "pending", "running", "success", "failure"),
            fieldNames(before.path("days").path(0)));
        assertEquals(today.toString(), before.path("days").path(6).path("date").asText());
        for (int i = 0; i < 7; i++) {
            assertEquals(
                today.minusDays(6 - i).toString(),
                before.path("days").path(i).path("date").asText());
        }

        setStatusAndTriggerTime(beforeMidnight, "SUCCESS", midnight.minusSeconds(1));
        setStatusAndTriggerTime(atMidnight, "FAILURE", midnight);
        JsonNode after = stats("7", "480");

        assertEquals(count(before, dayBefore, "success") + 1, count(after, dayBefore, "success"));
        assertEquals(count(before, dayOf, "failure") + 1, count(after, dayOf, "failure"));
        // 两次执行只是从今天挪到了前几天，总数不变。
        assertEquals(total(before), total(after));

        String createdOn = localDay(withoutTime);
        jdbcTemplate.update(
            "UPDATE pipeline_build SET created_at = NULL WHERE id = ?", withoutTime);
        JsonNode withoutTriggerTime = stats("7", "480");

        assertEquals(total(after) - 1, total(withoutTriggerTime));
        assertEquals(
            count(after, createdOn, "pending") - 1,
            count(withoutTriggerTime, createdOn, "pending"));
    }

    @Test
    void rejectsAWindowOutOfRange() throws Exception {
        for (String[] parameter :
            List.of(
                new String[] {"days", "0"},
                new String[] {"days", "32"},
                new String[] {"days", "x"},
                new String[] {"utcOffsetMinutes", "-721"},
                new String[] {"utcOffsetMinutes", "841"})) {
            mockMvc
                .perform(get("/pipeline-builds/stats").param(parameter[0], parameter[1]))
                .andExpect(status().isBadRequest());
        }

        JsonNode defaults = getJson(get("/pipeline-builds/stats"));
        assertEquals(0, defaults.path("utcOffsetMinutes").asInt());
        assertEquals(7, defaults.path("days").size());
        assertEquals(31, stats("31", "840").path("days").size());
        assertEquals(1, stats("1", "-720").path("days").size());
    }

    // ---- 准备数据 ----

    private FourBuilds fourBuilds() throws Exception {
        Long pipelineId = createArtifactPipeline(null);
        Long success = triggerBuild(pipelineId, null, selectedJson());
        processMessagesSuccessfully();
        Long failure = triggerBuild(pipelineId, null, selectedJson());
        Long running = triggerBuild(pipelineId, null, selectedJson());
        Long pending = triggerBuild(pipelineId, null, selectedJson());
        setStatus(failure, "FAILURE");
        setStatus(running, "RUNNING");
        return new FourBuilds(pipelineId, success, failure, running, pending);
    }

    private void setStatus(Long pipelineBuildId, String status) {
        jdbcTemplate.update(
            "UPDATE pipeline_build SET pipeline_status = ? WHERE id = ?", status, pipelineBuildId);
    }

    private void setStatusAndTriggerTime(Long pipelineBuildId, String status, LocalDateTime utc) {
        jdbcTemplate.update(
            "UPDATE pipeline_build SET pipeline_status = ?, created_at = ? WHERE id = ?",
            status,
            utc,
            pipelineBuildId);
    }

    /** 一条 GitHub 流水线，没有 Stage：读执行列表用不到它们。 */
    private Long insertGithubPipeline() {
        String pipelineUUID = uuid64();
        jdbcTemplate.update(
            """
            INSERT INTO pipeline_config (pipeline_uuid, pipeline_name, trigger_mode, trigger_match,
                                         trigger_origin, origin_id, branch_pattern)
            VALUES (?, 'github-pipeline', 'AUTOMATIC', 'ACCURATE', 'GITHUB', -1, 'main')
            """,
            pipelineUUID);
        return jdbcTemplate.queryForObject(
            "SELECT id FROM pipeline_config WHERE pipeline_uuid = ?", Long.class, pipelineUUID);
    }

    /** GitHub 流水线的一次执行和它的触发记录；deliveryId 是 null 时是一次手动执行。 */
    private Long insertGithubBuild(Long pipelineId, String deliveryId) {
        LocalDateTime now = utc(Instant.now().truncatedTo(ChronoUnit.MICROS));
        jdbcTemplate.update(
            """
            INSERT INTO pipeline_build (pipeline_id, pipeline_status, execution_attempt, created_at)
            VALUES (?, 'PENDING', 0, ?)
            """,
            pipelineId,
            now);
        Long pipelineBuildId =
            jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM pipeline_build WHERE pipeline_id = ?", Long.class, pipelineId);
        boolean webhook = deliveryId != null;
        jdbcTemplate.update(
            """
            INSERT INTO github_trigger (delivery_id, pipeline_id, pipeline_build_id,
                                        github_repository_id, github_repo_url, event_type, action,
                                        source_branch, target_branch, head_sha, legacy_record,
                                        created_at)
            VALUES (?, ?, ?, 101, 'https://github.com/octo/demo', ?, ?, ?, ?, ?, 0, ?)
            """,
            deliveryId,
            pipelineId,
            pipelineBuildId,
            webhook ? "pull_request" : null,
            webhook ? "opened" : null,
            webhook ? "feature/query" : null,
            webhook ? "main" : null,
            webhook ? "0123456789abcdef0123456789abcdef01234567" : null,
            now);
        return pipelineBuildId;
    }

    /** 制品库里的一个正式版本，上传名是 query。 */
    private static String artifact(String artifactName) {
        return selectedJson(artifactName, "query", "1.0.0", "jar", false, SIZE, SHA256);
    }

    /** 别的测试也用同一个制品库，制品名带上随机的部分，按制品筛选时只会找到这个测试的执行。 */
    private static String uniqueArtifactName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + ".jar";
    }

    // ---- 断言 ----

    /**
     * 详情里的 Stage 和 Job 与库里的一致：状态、尝试和时间相同，Stage 按 stageOrder 排列，stageId 和 Job 链
     * 上的 jobId 与流水线详情的 stageConfigs 相同。
     */
    private void assertStagesMatchTheDatabase(Long buildId, JsonNode detail, JsonNode pipeline)
        throws Exception {
        Map<Long, List<Instant>> stageTimes =
            times(
                "SELECT id, started_at, finished_at FROM stage_build WHERE pipeline_build_id = ?",
                buildId);
        Map<Long, List<Instant>> jobTimes =
            times(
                """
                SELECT j.id, j.started_at, j.finished_at
                  FROM job_build j JOIN stage_build s ON s.id = j.stage_build_id
                 WHERE s.pipeline_build_id = ?
                """,
                buildId);
        Map<String, String> stages = new TreeMap<>();
        Map<String, String> jobs = new TreeMap<>();
        JsonNode stageConfigs = pipeline.path("stageConfigs");
        assertEquals(stageConfigs.size(), detail.path("stages").size());
        for (int i = 0; i < stageConfigs.size(); i++) {
            JsonNode stage = detail.path("stages").path(i);
            JsonNode stageConfig = stageConfigs.path(i);
            assertEquals(STAGE_FIELDS, fieldNames(stage));
            assertEquals(i, stage.path("stageOrder").asInt());
            assertEquals(stageConfig.path("id").asLong(), stage.path("stageId").asLong());
            assertEquals(stageConfig.path("name").asText(), stage.path("name").asText());
            assertEquals(stageTimes.get(stage.path("stageBuildId").asLong()), timesOf(stage));
            stages.put(stage.path("name").asText(), stateOf(stage));

            JsonNode chains = stage.path("chains");
            JsonNode configChains = stageConfig.path("jobs");
            assertEquals(configChains.size(), chains.size());
            for (int c = 0; c < configChains.size(); c++) {
                assertEquals(configChains.path(c).size(), chains.path(c).size());
                for (int k = 0; k < configChains.path(c).size(); k++) {
                    JsonNode job = chains.path(c).path(k);
                    JsonNode jobConfig = configChains.path(c).path(k);
                    assertEquals(JOB_FIELDS, fieldNames(job));
                    assertEquals(jobConfig.path("id").asLong(), job.path("jobId").asLong());
                    assertEquals(jobConfig.path("name").asText(), job.path("name").asText());
                    assertEquals(
                        jobConfig.path("pluginType").asText(), job.path("pluginType").asText());
                    assertEquals(jobTimes.get(job.path("jobBuildId").asLong()), timesOf(job));
                    jobs.put(job.path("name").asText(), stateOf(job));
                }
            }
        }
        assertEquals(stageStates(buildId), stages);
        assertEquals(jobStates(buildId), jobs);
    }

    private static String stateOf(JsonNode node) {
        return node.path("status").asText() + "/" + node.path("executionAttempt").asInt();
    }

    private static List<Instant> timesOf(JsonNode node) {
        List<Instant> times = new ArrayList<>();
        for (String field : List.of("startedAt", "finishedAt")) {
            times.add(node.path(field).isNull() ? null : Instant.parse(node.path(field).asText()));
        }
        return times;
    }

    /** 每一行的 ID 和它的开始、结束时间。 */
    private Map<Long, List<Instant>> times(String sql, Long pipelineBuildId) {
        Map<Long, List<Instant>> times = new HashMap<>();
        jdbcTemplate.query(
            sql,
            row -> {
                List<Instant> pair = new ArrayList<>();
                pair.add(instant(row, 2));
                pair.add(instant(row, 3));
                times.put(row.getLong(1), pair);
            },
            pipelineBuildId);
        return times;
    }

    /** 库里的时间是 UTC。 */
    private static Instant instant(ResultSet row, int column) throws SQLException {
        LocalDateTime utc = row.getObject(column, LocalDateTime.class);
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** 执行的触发时间在北京时间的哪一天。 */
    private String localDay(Long pipelineBuildId) {
        LocalDateTime createdAt =
            jdbcTemplate.queryForObject(
                "SELECT created_at FROM pipeline_build WHERE id = ?",
                LocalDateTime.class,
                pipelineBuildId);
        assertNotNull(createdAt);
        return LocalDate.ofInstant(createdAt.toInstant(ZoneOffset.UTC), BEIJING).toString();
    }

    private static long count(JsonNode stats, String date, String status) {
        for (JsonNode day : stats.path("days")) {
            if (day.path("date").asText().equals(date)) {
                return day.path(status).asLong();
            }
        }
        throw new AssertionError("no day " + date + " in " + stats);
    }

    private static long total(JsonNode stats) {
        long total = 0;
        for (JsonNode day : stats.path("days")) {
            for (String status : List.of("pending", "running", "success", "failure")) {
                total += day.path(status).asLong();
            }
        }
        return total;
    }

    private static Map<String, Long> counts(
        long running, long pending, long success, long failure) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("RUNNING", running);
        counts.put("PENDING", pending);
        counts.put("SUCCESS", success);
        counts.put("FAILURE", failure);
        return counts;
    }

    private static Map<String, Long> statusCounts(JsonNode page) {
        Map<String, Long> counts = new LinkedHashMap<>();
        page.path("statusCounts")
            .fields()
            .forEachRemaining(entry -> counts.put(entry.getKey(), entry.getValue().asLong()));
        return counts;
    }

    // ---- 请求 ----

    /** 某条流水线唯一的那一次执行。 */
    private JsonNode onlyBuildOf(Long pipelineId) throws Exception {
        JsonNode page = list("pipelineId", pipelineId.toString());
        assertEquals(1, page.path("total").asLong());
        return page.path("items").path(0);
    }

    /** GET /pipeline-builds，参数成对给出。 */
    private JsonNode list(String... parameters) throws Exception {
        return getJson(request(parameters));
    }

    private static MockHttpServletRequestBuilder request(String... parameters) {
        MockHttpServletRequestBuilder request = get("/pipeline-builds");
        for (int i = 0; i < parameters.length; i += 2) {
            request.param(parameters[i], parameters[i + 1]);
        }
        return request;
    }

    private JsonNode stats(String days, String utcOffsetMinutes) throws Exception {
        return getJson(
            get("/pipeline-builds/stats")
                .param("days", days)
                .param("utcOffsetMinutes", utcOffsetMinutes));
    }

    /** 部署结果接口里的部署记录。 */
    private JsonNode deploymentsOf(Long buildId) throws Exception {
        return getJson(get("/pipeline-builds/{id}/deployments", buildId)).path("deployments");
    }

    private JsonNode getJson(MockHttpServletRequestBuilder request) throws Exception {
        return objectMapper.readTree(
            mockMvc
                .perform(request)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.path("items").forEach(item -> ids.add(item.path("id").asLong()));
        return ids;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
