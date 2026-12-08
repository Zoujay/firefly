package firefly.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.artifact.support.ArtifactPipelineIntegrationTestSupport;
import firefly.constant.BuildStatus;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.dao.outbox.IOutboxEventDao;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.model.outbox.OutboxEvent;
import firefly.model.stage.StageBuild;
import firefly.service.messagecenter.BusinessMessageUUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 手动执行 ARTIFACT 触发源的流水线：真实的 Controller、Service 和 MySQL，加一个模拟的制品库服务。
 *
 * <p>要证明的是：所选制品在建单事务开始之前向制品库服务核对；核对通过才建单，并把制品库服务
 * 返回的信息写成这次构建的快照；任何一步不通过，都不留下构建记录。
 */
class ArtifactPipelineTriggerIntegrationTests extends ArtifactPipelineIntegrationTestSupport {

    private static final String ARTIFACT_NAME = "order-service-1.8.2.jar";
    private static final String SNAPSHOT_NAME = "order-service-1.9.0-SNAPSHOT.jar";
    private static final String SNAPSHOT_SHA256 =
        "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae";

    /** 一次构建会写到的表：各一行（这条流水线只有一个 Stage、一个 Job）。 */
    private static final Map<String, Long> ONE_ARTIFACT_BUILD =
        Map.of(
            "pipeline_build", 1L,
            "stage_build", 1L,
            "job_build", 1L,
            "text_plugin_build", 1L,
            "artifact_trigger", 1L,
            "outbox_event", 1L);

    @Autowired
    private IPipelineBuildDao pipelineBuildDao;

    @Autowired
    private IStageBuildDao stageBuildDao;

    @Autowired
    private IJobBuildDao jobBuildDao;

    @Autowired
    private IOutboxEventDao outboxEventDao;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void savesTheSelectedArtifactAsTheSnapshotOfTheBuild() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(
            HttpMethod.GET, selectedPath(ARTIFACT_NAME, "order-service"), json(selectedJson()));

        MvcResult result =
            trigger(pipelineId, "ARTIFACT", selection(ARTIFACT_NAME))
                .andExpect(status().isOk())
                .andReturn();
        Long buildId = Long.valueOf(result.getResponse().getContentAsString());

        // 所选制品是在建单事务开始之前核对的：那时没有事务，也还没有任何构建记录。
        assertCalledOnceBeforeAnyWrite(before);
        assertRowsAdded(before, ONE_ARTIFACT_BUILD);

        // 快照的每一项都来自制品库服务的响应。
        ArtifactTriggerEntity snapshot =
            artifactTriggerDao.findByPipelineBuildId(buildId).orElseThrow();
        assertEquals(pipelineId, snapshot.getPipelineId());
        assertEquals(buildId, snapshot.getPipelineBuildId());
        assertEquals(REPOSITORY_ID, snapshot.getRepositoryId());
        assertEquals("demo", snapshot.getRepositoryName());
        assertEquals(ARTIFACT_NAME, snapshot.getArtifactName());
        assertEquals("order-service", snapshot.getUploadName());
        assertEquals("1.8.2", snapshot.getVersion());
        assertEquals("jar", snapshot.getExtension());
        assertEquals(Boolean.FALSE, snapshot.getSnapshot());
        assertEquals(SIZE, snapshot.getSizeBytes());
        assertEquals(SHA256, snapshot.getSha256());
        assertEquals(
            LocalDateTime.of(2026, 12, 8, 7, 30, 0, 123_456_000), snapshot.getUploadedAt());
        assertEquals("", snapshot.getSelectedBy());
        assertNotNull(snapshot.getCreatedAt());

        // 构建本身也建好了。
        assertEquals(pipelineId, pipelineBuildDao.findById(buildId).orElseThrow().getPipelineID());
        List<StageBuild> stageBuilds = stageBuildDao.getStageBuildByPipelineBuildID(buildId);
        assertEquals(1, stageBuilds.size());
        assertEquals(1, jobBuildDao.getJobBuildsByStageBuildID(stageBuilds.get(0).getId()).size());
    }

    /** SNAPSHOT 制品可以选；触发记录与构建一一对应，同一条流水线执行两次，各有各的快照。 */
    @Test
    void everyBuildHasItsOwnSnapshot() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");

        Long first = triggerBuild(pipelineId, "order-service", selectedJson());
        Long second =
            triggerBuild(
                pipelineId,
                "order-service",
                selectedJson(
                    SNAPSHOT_NAME,
                    "order-service",
                    "1.9.0-SNAPSHOT",
                    "jar",
                    true,
                    1_024L,
                    SNAPSHOT_SHA256));

        assertNotEquals(first, second);
        ArtifactTriggerEntity release =
            artifactTriggerDao.findByPipelineBuildId(first).orElseThrow();
        ArtifactTriggerEntity snapshot =
            artifactTriggerDao.findByPipelineBuildId(second).orElseThrow();
        assertNotEquals(release.getId(), snapshot.getId());
        assertEquals(ARTIFACT_NAME, release.getArtifactName());
        assertEquals(Boolean.FALSE, release.getSnapshot());
        assertEquals(SHA256, release.getSha256());
        assertEquals(SNAPSHOT_NAME, snapshot.getArtifactName());
        assertEquals("1.9.0-SNAPSHOT", snapshot.getVersion());
        assertEquals(Boolean.TRUE, snapshot.getSnapshot());
        assertEquals(1_024L, snapshot.getSizeBytes());
        assertEquals(SNAPSHOT_SHA256, snapshot.getSha256());
    }

    /** 流水线没有限定上传名时，请求里不带 uploadName：范围是整个制品库。 */
    @Test
    void aPipelineWithoutAnUploadNameRestrictionSendsNoUploadName() throws Exception {
        Long pipelineId = createArtifactPipeline(null);

        // triggerBuild() 期望的请求地址里没有 uploadName；多带一个参数就对不上，触发会失败。
        Long buildId = triggerBuild(pipelineId, null, selectedJson());

        assertTrue(artifactTriggerDao.findByPipelineBuildId(buildId).isPresent());
    }

    /** 制品信息不进入 Kafka：发往 Pipeline Topic 的消息仍然只带构建的标识。 */
    @Test
    void theOutboxMessageCarriesIdsOnly() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");

        Long buildId = triggerBuild(pipelineId, "order-service", selectedJson());

        OutboxEvent event =
            outboxEventDao
                .findByMessageUUID(BusinessMessageUUID.pipeline(buildId, 0, BuildStatus.RUNNING))
                .orElseThrow();
        JsonNode payload = objectMapper.readTree(event.getPayload());
        Set<String> fields = new TreeSet<>();
        payload.fieldNames().forEachRemaining(fields::add);
        assertEquals(
            Set.of(
                "messageUUID", "pipelineID", "pipelineBuildID", "buildStatus", "executionAttempt"),
            fields);
        assertEquals(pipelineId, payload.get("pipelineID").asLong());
        assertEquals(buildId, payload.get("pipelineBuildID").asLong());
        for (String value : List.of(ARTIFACT_NAME, "order-service", SHA256, REPOSITORY_ID)) {
            assertFalse(event.getPayload().contains(value), event.getPayload());
        }
        // 提交之后才交给发布者；这里等到它被调用，免得这次异步调用落进后面的测试。
        verify(outboxPublisher, timeout(2_000)).publishOnce(event.getId());
    }

    /** 每次执行都必须选中一个制品。 */
    @ParameterizedTest
    @NullSource
    @ValueSource(
        strings = {
            "null",
            "{}",
            "{\"artifactName\": null}",
            "{\"artifactName\": \"\"}",
            "{\"artifactName\": \"   \"}"
        })
    void rejectsARunWithoutASelection(String triggerInput) throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();

        ResultActions result = trigger(pipelineId, "ARTIFACT", triggerInput);

        expectError(result, 400, "ARTIFACT_SELECTION_REQUIRED");
        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
    }

    /**
     * triggerInput 只有 artifactName 一个字段：客户端不能指定制品库，也不能提交大小或 SHA-256。
     */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"repositoryId\": \"another\"}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"sizeBytes\": 1}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"sha256\": \"" + SHA256 + "\"}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"uploadName\": \"order-service\"}",
            "{\"artifactName\": 42}",
            "[\"order-service-1.8.2.jar\"]",
            "\"order-service-1.8.2.jar\""
        })
    void rejectsASelectionThatIsNotJustAnArtifactName(String triggerInput) throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();

        ResultActions result = trigger(pipelineId, "ARTIFACT", triggerInput);

        expectError(result, 400, "ARTIFACT_SELECTION_INVALID");
        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
    }

    /** 这样的名称不可能是一个制品：不用问制品库服务，直接按查不到处理。 */
    @ParameterizedTest
    @ValueSource(strings = {"../order-service-1.8.2.jar", "order service.jar", "a/b.jar", ".jar"})
    void aNameThatCannotBeAnArtifactIsNotFound(String artifactName) throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();

        ResultActions result = trigger(pipelineId, "ARTIFACT", selection(artifactName));

        expectError(result, 404, "ARTIFACT_NOT_FOUND");
        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
    }

    /**
     * 制品库服务拒绝这次选择：它的状态码、错误码和消息原样返回，不留下任何构建记录。
     */
    @ParameterizedTest
    @CsvSource({
        "404, ARTIFACT_NOT_FOUND, Artifact was not found",
        "404, ARTIFACT_REPOSITORY_NOT_FOUND, Artifact repository was not found",
        "400, ARTIFACT_SELECTION_NOT_ALLOWED, Artifact does not belong to this upload name",
        "400, ARTIFACT_SELECTION_OUT_OF_RANGE, Artifact is not among the most recent 7",
        "400, ARTIFACT_NAME_INVALID, artifactName is not a valid artifact name"
    })
    void returnsTheErrorOfTheArtifactServiceAsIs(int status, String code, String message)
        throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(
            HttpMethod.GET,
            selectedPath(ARTIFACT_NAME, "order-service"),
            error(status, code, message));

        ResultActions result = trigger(pipelineId, "ARTIFACT", selection(ARTIFACT_NAME));

        expectError(result, status, code);
        result.andExpect(jsonPath("$.message").value(message));
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
    }

    /** 制品库服务不可用：返回 503，不留下任何构建记录，也不重试。 */
    @ParameterizedTest
    @MethodSource("unavailable")
    void failsWithServiceUnavailableWhenTheArtifactServiceIsDown(ResponseCreator failure)
        throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(
            HttpMethod.GET, selectedPath(ARTIFACT_NAME, "order-service"), failure);

        ResultActions result = trigger(pipelineId, "ARTIFACT", selection(ARTIFACT_NAME));

        expectError(result, 503, "ARTIFACT_SERVICE_UNAVAILABLE");
        // 恰好一次请求：多出来的请求（重试）会被模拟的制品库服务拒绝。
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
    }

    /** 请求里的 triggerOrigin 必须与流水线配置一致：不一致是 400，不能落到 500。 */
    @Test
    void aTriggerOriginThatDoesNotMatchThePipelineIsABadRequest() throws Exception {
        Long artifactPipeline = createArtifactPipeline("order-service");
        Long volcanoPipeline = createVolcanoPipeline();
        Map<String, Long> before = artifactService.rowCounts();

        trigger(artifactPipeline, "VOLCANO", null).andExpect(status().isBadRequest());
        trigger(artifactPipeline, "GITHUB", selection(ARTIFACT_NAME))
            .andExpect(status().isBadRequest());
        trigger(volcanoPipeline, "ARTIFACT", selection(ARTIFACT_NAME))
            .andExpect(status().isBadRequest());

        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
    }

    @Test
    void anUnknownPipelineIsNotFound() throws Exception {
        Map<String, Long> before = artifactService.rowCounts();

        trigger(Long.MAX_VALUE, "ARTIFACT", selection(ARTIFACT_NAME))
            .andExpect(status().isNotFound());

        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
    }

    /**
     * 别的触发源不问制品库服务，所以它不可用时这些流水线照常执行。这里没有声明任何期望：对制品库
     * 服务的任何请求都会让执行失败。
     */
    @Test
    void aPipelineOfAnotherTriggerOriginRunsWithoutTheArtifactService() throws Exception {
        Long pipelineId = createVolcanoPipeline();
        Map<String, Long> before = artifactService.rowCounts();

        trigger(pipelineId, "VOLCANO", null).andExpect(status().isOk());

        assertArtifactServiceNotCalled();
        assertRowsAdded(
            before,
            Map.of(
                "pipeline_build", 1L,
                "stage_build", 1L,
                "job_build", 1L,
                "text_plugin_build", 1L,
                "volcano_trigger", 1L,
                "outbox_event", 1L));
    }
}
