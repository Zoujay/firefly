package firefly.artifact;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.support.ArtifactPipelineIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;

/**
 * 流水线可选制品接口（GET /api/pipelines/{pipelineId}/selectable-artifacts）：真实的 Controller、
 * Service 和 MySQL，加一个模拟的制品库服务。
 *
 * <p>要证明的是：它带着这条流水线自己的制品库、限定的上传名和配置里的 N 去问制品库服务，把结果
 * 原样分页返回。模拟的制品库服务按完整的地址匹配请求，所以参数多了、少了、错了都会让请求失败。
 */
class PipelineSelectableArtifactsIntegrationTests extends ArtifactPipelineIntegrationTestSupport {

    private static final String ARTIFACT_NAME = "order-service-1.8.2.jar";
    private static final String SNAPSHOT_NAME = "order-service-1.9.0-SNAPSHOT.jar";

    /** 最近上传的两个制品，新的在前：一个 SNAPSHOT，一个正式版本。 */
    private static final String ITEMS =
        """
        {
          "artifactName": "%s",
          "uploadName": "order-service",
          "version": "1.9.0-SNAPSHOT",
          "snapshot": true,
          "sizeBytes": 1024,
          "sha256": "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae",
          "uploadedAt": "2026-12-08T07:45:00Z",
          "uploadedBy": ""
        },
        {
          "artifactName": "%s",
          "uploadName": "order-service",
          "version": "1.8.2",
          "snapshot": false,
          "sizeBytes": %d,
          "sha256": "%s",
          "uploadedAt": "2026-12-08T07:30:00.123456Z",
          "uploadedBy": ""
        }
        """
            .formatted(SNAPSHOT_NAME, ARTIFACT_NAME, SIZE, SHA256);

    @Test
    void listsWhatThePipelineCanSelect() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(
            HttpMethod.GET, listPath(1, 20, "order-service"), json(listJson(1, 20, 2, ITEMS)));

        list(pipelineId, "")
            .andExpect(status().isOk())
            // 制品库的引用、名称和类型。
            .andExpect(jsonPath("$.repository.id").value(REPOSITORY_ID))
            .andExpect(jsonPath("$.repository.name").value("demo"))
            .andExpect(jsonPath("$.repository.type").value("JAVA"))
            // 触发源限定的上传名，以及 N 的当前值。
            .andExpect(jsonPath("$.uploadName").value("order-service"))
            .andExpect(jsonPath("$.selectableLimit").value(LIMIT))
            .andExpect(jsonPath("$.limit").doesNotExist())
            // 分页信息和各个制品都是制品库服务返回的。
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.size").value(20))
            .andExpect(jsonPath("$.total").value(2))
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].artifactName").value(SNAPSHOT_NAME))
            .andExpect(jsonPath("$.items[0].uploadName").value("order-service"))
            .andExpect(jsonPath("$.items[0].version").value("1.9.0-SNAPSHOT"))
            .andExpect(jsonPath("$.items[0].snapshot").value(true))
            .andExpect(jsonPath("$.items[0].sizeBytes").value(1_024))
            .andExpect(jsonPath("$.items[0].uploadedAt").value("2026-12-08T07:45:00Z"))
            .andExpect(jsonPath("$.items[0].uploadedBy").value(""))
            .andExpect(jsonPath("$.items[1].artifactName").value(ARTIFACT_NAME))
            .andExpect(jsonPath("$.items[1].version").value("1.8.2"))
            .andExpect(jsonPath("$.items[1].snapshot").value(false))
            .andExpect(jsonPath("$.items[1].sizeBytes").value(SIZE))
            .andExpect(jsonPath("$.items[1].sha256").value(SHA256))
            .andExpect(jsonPath("$.items[1].uploadedAt").value("2026-12-08T07:30:00.123456Z"));

        // 调用制品库服务时没有事务；这个接口只读，什么都不写。
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
    }

    /** 请求里的 page 和 size 交给制品库服务；分页是它在最近 N 个的范围之内做的。 */
    @Test
    void passesThePageAndSizeToTheArtifactService() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        artifactService.expect(
            HttpMethod.GET, listPath(3, 5, "order-service"), json(listJson(3, 5, 7, "")));

        list(pipelineId, "?page=3&size=5")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(3))
            .andExpect(jsonPath("$.size").value(5))
            .andExpect(jsonPath("$.total").value(7))
            .andExpect(jsonPath("$.items.length()").value(0));

        artifactService.verify();
    }

    /** 流水线没有限定上传名：请求里不带 uploadName，响应里的 uploadName 为空。 */
    @Test
    void aPipelineWithoutAnUploadNameRestrictionListsTheWholeRepository() throws Exception {
        Long pipelineId = createArtifactPipeline(null);
        artifactService.expect(
            HttpMethod.GET, listPath(1, 20, null), json(listJson(1, 20, 2, ITEMS)));

        list(pipelineId, "")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.uploadName").value(""))
            .andExpect(jsonPath("$.selectableLimit").value(LIMIT))
            .andExpect(jsonPath("$.items.length()").value(2));

        artifactService.verify();
    }

    @ParameterizedTest
    @CsvSource({"page, 0", "page, -1", "page, x", "size, 0", "size, 101", "size, x"})
    void rejectsAnInvalidPageOrSize(String name, String value) throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");

        list(pipelineId, "?" + name + "=" + value).andExpect(status().isBadRequest());

        assertArtifactServiceNotCalled();
    }

    /** 一页最多 100 个。 */
    @Test
    void acceptsTheLargestPageSize() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        artifactService.expect(
            HttpMethod.GET, listPath(1, 100, "order-service"), json(listJson(1, 100, 2, ITEMS)));

        list(pipelineId, "?size=100").andExpect(status().isOk());

        artifactService.verify();
    }

    /** 不是由制品库触发的流水线，以及不存在的流水线，都没有可选的制品。 */
    @Test
    void aPipelineWithoutAnArtifactRepositoryIsNotFound() throws Exception {
        Long volcanoPipeline = createVolcanoPipeline();

        expectError(list(volcanoPipeline, ""), 404, "ARTIFACT_REPOSITORY_NOT_FOUND");
        expectError(list(Long.MAX_VALUE, ""), 404, "ARTIFACT_REPOSITORY_NOT_FOUND");

        assertArtifactServiceNotCalled();
    }

    /** 制品库服务返回的错误原样返回，例如制品库在流水线创建之后被删掉了。 */
    @Test
    void returnsTheErrorOfTheArtifactServiceAsIs() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        artifactService.expect(
            HttpMethod.GET,
            listPath(1, 20, "order-service"),
            error(404, "ARTIFACT_REPOSITORY_NOT_FOUND", "Artifact repository was not found"));

        ResultActions result = list(pipelineId, "");

        expectError(result, 404, "ARTIFACT_REPOSITORY_NOT_FOUND");
        result.andExpect(jsonPath("$.message").value("Artifact repository was not found"));
        artifactService.verify();
    }

    @ParameterizedTest
    @MethodSource("unavailable")
    void failsWithServiceUnavailableWhenTheArtifactServiceIsDown(ResponseCreator failure)
        throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        artifactService.expect(HttpMethod.GET, listPath(1, 20, "order-service"), failure);

        expectError(list(pipelineId, ""), 503, "ARTIFACT_SERVICE_UNAVAILABLE");

        artifactService.verify();
    }

    private ResultActions list(Long pipelineId, String query) throws Exception {
        return mockMvc.perform(
            get("/api/pipelines/" + pipelineId + "/selectable-artifacts" + query));
    }

    /**
     * 制品库服务"可选制品"接口的路径和查询串：N 是测试配置的 7，uploadName 为 null 表示流水线
     * 没有限定上传名。
     */
    private static String listPath(int page, int size, String uploadName) {
        return INTERNAL_PATH
            + "/selectable-artifacts?limit="
            + LIMIT
            + "&page="
            + page
            + "&size="
            + size
            + (uploadName == null ? "" : "&uploadName=" + uploadName);
    }

    private static String listJson(int page, int size, long total, String items) {
        return """
            {
              "repository": {"id": "%s", "name": "demo", "type": "JAVA"},
              "limit": %d,
              "items": [%s],
              "page": %d,
              "size": %d,
              "total": %d
            }
            """
            .formatted(REPOSITORY_ID, LIMIT, items, page, size, total);
    }
}
