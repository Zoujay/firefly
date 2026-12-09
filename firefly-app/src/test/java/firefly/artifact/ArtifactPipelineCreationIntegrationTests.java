package firefly.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.model.ArtifactTriggerConfigEntity;
import firefly.artifact.support.ArtifactPipelineIntegrationTestSupport;
import firefly.constant.TriggerOrigin;
import firefly.model.pipeline.PipelineModel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 创建 ARTIFACT 触发源的流水线：真实的 Controller、Service 和 MySQL，加一个模拟的制品库服务。
 *
 * <p>要证明的是两件事：校验（包括向制品库服务确认制品库）发生在创建流水线的事务开始之前；任何
 * 一步不通过，都不留下流水线配置。
 */
class ArtifactPipelineCreationIntegrationTests extends ArtifactPipelineIntegrationTestSupport {

    /** 创建一条流水线会写到的配置表：各一行。 */
    private static final Map<String, Long> ONE_PIPELINE =
        Map.of(
            "pipeline_config", 1L,
            "stage_config", 1L,
            "job_config", 1L,
            "job_relation", 1L,
            "text_plugin_config", 1L);

    @Test
    void createsAPipelineThatIsTriggeredByAnArtifactRepository() throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "ARTIFACT",
                    "MANUAL",
                    originInfo(REPOSITORY_ID, "order-service")))
            .andExpect(status().isOk())
            .andExpect(content().string(pipelineUUID));

        // 向制品库服务确认制品库时没有事务，并且那时还什么都没有写。
        assertCalledOnceBeforeAnyWrite(before);
        PipelineModel pipeline = pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID);
        assertEquals(TriggerOrigin.ARTIFACT, pipeline.getTriggerOrigin());
        ArtifactTriggerConfigEntity config =
            triggerConfigDao.findByPipelineId(pipeline.getId()).orElseThrow();
        assertEquals(config.getId(), pipeline.getOriginID());
        assertEquals(REPOSITORY_ID, config.getRepositoryId());
        assertEquals("order-service", config.getUploadName());
        assertNotNull(config.getCreatedAt());
        assertEquals(config.getCreatedAt(), config.getUpdatedAt());
        assertRowsAdded(before, with(ONE_PIPELINE, "artifact_trigger_config"));
    }

    /** uploadName 是可选的：不提供时保存为空字符串，表示不限定上传名。 */
    @Test
    void createsAPipelineWithoutAnUploadNameRestriction() throws Exception {
        String pipelineUUID = uuid64();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        createPipeline(
                pipelineBody(pipelineUUID, "ARTIFACT", "MANUAL", originInfo(REPOSITORY_ID, null)))
            .andExpect(status().isOk());

        artifactService.verify();
        Long pipelineId = pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
        assertEquals(
            "", triggerConfigDao.findByPipelineId(pipelineId).orElseThrow().getUploadName());
    }

    /** 不要求此时已有这个上传名的制品：创建时只问制品库本身，不问制品。 */
    @Test
    void asksTheArtifactServiceForTheRepositoryOnly() throws Exception {
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        createPipeline(
                pipelineBody(
                    uuid64(),
                    "ARTIFACT",
                    "MANUAL",
                    originInfo(REPOSITORY_ID, "not-uploaded-yet")))
            .andExpect(status().isOk());

        // 只声明了"查询单个制品库"这一个请求；别的请求会让创建失败。
        artifactService.verify();
        assertEquals(1, artifactService.calls().size());
    }

    /** branchPattern 对这个触发源不适用：带着它也照常创建，不因此被拒绝。 */
    @Test
    void doesNotRejectABranchPattern() throws Exception {
        String pipelineUUID = uuid64();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "ARTIFACT",
                    "MANUAL",
                    originInfo(REPOSITORY_ID, "order-service"),
                    "\"branchPattern\": \"release/\","))
            .andExpect(status().isOk());

        assertNotNull(pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID));
    }

    /** originInfo 本身不合格：不用问制品库服务就拒绝，不留下流水线配置。 */
    @ParameterizedTest
    @MethodSource("invalidOriginInfos")
    void rejectsAnInvalidOriginInfoWithoutCallingTheArtifactService(
        String originInfo, int status, String code) throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();

        ResultActions result =
            createPipeline(pipelineBody(pipelineUUID, "ARTIFACT", "MANUAL", originInfo));

        expectError(result, status, code);
        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
        assertNull(pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID));
    }

    static Stream<Arguments> invalidOriginInfos() {
        String repository = "\"repositoryId\": \"" + REPOSITORY_ID + "\"";
        return Stream.of(
            // 缺少 repositoryId。
            Arguments.of("{}", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("{\"uploadName\": \"order-service\"}", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("{\"repositoryId\": null}", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("{\"repositoryId\": \"\"}", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("{\"repositoryId\": \"   \"}", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("{\"repositoryId\": 42}", 400, "ARTIFACT_REPOSITORY_INVALID"),
            // originInfo 不是对象。
            Arguments.of("null", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("\"" + REPOSITORY_ID + "\"", 400, "ARTIFACT_REPOSITORY_INVALID"),
            Arguments.of("[]", 400, "ARTIFACT_REPOSITORY_INVALID"),
            // 这样的值不可能是某个制品库的标识。
            Arguments.of(
                "{\"repositoryId\": \"no such/repository\"}",
                404,
                "ARTIFACT_REPOSITORY_NOT_FOUND"),
            Arguments.of(
                "{\"repositoryId\": \"" + "r".repeat(65) + "\"}",
                404,
                "ARTIFACT_REPOSITORY_NOT_FOUND"),
            // uploadName 不符合上传名的要求。
            Arguments.of(
                "{" + repository + ", \"uploadName\": \"order service\"}",
                400,
                "ARTIFACT_NAME_INVALID"),
            Arguments.of(
                "{" + repository + ", \"uploadName\": \"../order-service\"}",
                400,
                "ARTIFACT_NAME_INVALID"),
            Arguments.of(
                "{" + repository + ", \"uploadName\": \"" + "n".repeat(129) + "\"}",
                400,
                "ARTIFACT_NAME_INVALID"),
            Arguments.of(
                "{" + repository + ", \"uploadName\": 7}", 400, "ARTIFACT_NAME_INVALID"));
    }

    /** 制品每次执行时才选，所以只能手动触发。 */
    @Test
    void rejectsTheAutomaticTriggerModel() throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();

        ResultActions result =
            createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "ARTIFACT",
                    "AUTOMATIC",
                    originInfo(REPOSITORY_ID, "order-service")));

        expectError(result, 400, "ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED");
        assertArtifactServiceNotCalled();
        assertNothingWritten(before);
        assertNull(pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID));
    }

    /** 制品库服务说没有这个制品库：它的状态码、错误码和消息原样返回。 */
    @Test
    void rejectsARepositoryThatTheArtifactServiceDoesNotKnow() throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(
            HttpMethod.GET,
            REPOSITORY_PATH,
            error(404, "ARTIFACT_REPOSITORY_NOT_FOUND", "Artifact repository was not found"));

        ResultActions result =
            createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "ARTIFACT",
                    "MANUAL",
                    originInfo(REPOSITORY_ID, "order-service")));

        expectError(result, 404, "ARTIFACT_REPOSITORY_NOT_FOUND");
        result.andExpect(jsonPath("$.message").value("Artifact repository was not found"));
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
        assertNull(pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID));
    }

    /** 制品库存在但不是 ACTIVE：和不存在一样，不能选。 */
    @Test
    void rejectsARepositoryThatIsNotActive() throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("DISABLED")));

        ResultActions result =
            createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "ARTIFACT",
                    "MANUAL",
                    originInfo(REPOSITORY_ID, "order-service")));

        expectError(result, 404, "ARTIFACT_REPOSITORY_NOT_FOUND");
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
        assertNull(pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID));
    }

    /** 制品库服务不可用：返回 503，不留下任何记录，也不重试。 */
    @ParameterizedTest
    @MethodSource("unavailable")
    void failsWithServiceUnavailableWhenTheArtifactServiceIsDown(ResponseCreator failure)
        throws Exception {
        String pipelineUUID = uuid64();
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, failure);

        ResultActions result =
            createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "ARTIFACT",
                    "MANUAL",
                    originInfo(REPOSITORY_ID, "order-service")));

        expectError(result, 503, "ARTIFACT_SERVICE_UNAVAILABLE");
        // 恰好一次请求：多出来的请求（重试）会被模拟的制品库服务拒绝。
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
        assertNull(pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID));
    }

    /**
     * 别的触发源不问制品库服务，所以它不可用时这些流水线照常创建。这里没有声明任何期望：对制品库
     * 服务的任何请求都会让创建失败。
     */
    @Test
    void createsAPipelineOfAnotherTriggerOriginWithoutTheArtifactService() throws Exception {
        Map<String, Long> before = artifactService.rowCounts();

        Long pipelineId = createVolcanoPipeline();

        assertArtifactServiceNotCalled();
        assertRowsAdded(before, with(ONE_PIPELINE, "volcano_engine"));
        assertTrue(triggerConfigDao.findByPipelineId(pipelineId).isEmpty());
    }

    private static Map<String, Long> with(Map<String, Long> rows, String table) {
        Map<String, Long> all = new HashMap<>(rows);
        all.put(table, 1L);
        return all;
    }
}
