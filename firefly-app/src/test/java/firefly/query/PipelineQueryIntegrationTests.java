package firefly.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** GET /api/pipelines 和 GET /api/pipelines/{pipelineId} */
class PipelineQueryIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    private static final List<String> PAGE_FIELDS = List.of("items", "page", "size", "total");

    private static final List<String> SUMMARY_FIELDS =
        List.of(
            "id",
            "uuid",
            "name",
            "triggerOrigin",
            "triggerMode",
            "triggerMatch",
            "branchPattern",
            "originInfo",
            "stageCount",
            "jobCount",
            "deployJobCount",
            "latestBuild");

    private static final List<String> DETAIL_FIELDS =
        List.of(
            "id",
            "uuid",
            "name",
            "triggerOrigin",
            "triggerMode",
            "triggerMatch",
            "branchPattern",
            "originInfo",
            "stageCount",
            "jobCount",
            "deployJobCount",
            "stageConfigs");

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

    @Autowired
    private ObjectMapper objectMapper;

    // ---- GET /api/pipelines ----

    /** 新建的在前；分页参数照用，total 是全部流水线的数量。 */
    @Test
    void listsThePipelinesNewestFirstPageByPage() throws Exception {
        Long older = createArtifactPipeline(null);
        Long newer = createVolcanoPipeline();
        long count = pipelineConfigDao.count();

        JsonNode first = getJson(get("/api/pipelines").param("size", "2"));

        assertEquals(PAGE_FIELDS, fieldNames(first));
        assertEquals(List.of(newer, older), ids(first));
        assertEquals(1, first.path("page").asInt());
        assertEquals(2, first.path("size").asInt());
        assertEquals(count, first.path("total").asLong());

        JsonNode second = getJson(get("/api/pipelines").param("size", "1").param("page", "2"));

        assertEquals(List.of(older), ids(second));
        assertEquals(2, second.path("page").asInt());
        assertEquals(1, second.path("size").asInt());
        assertEquals(count, second.path("total").asLong());

        JsonNode defaults = getJson(get("/api/pipelines"));
        assertEquals(1, defaults.path("page").asInt());
        assertEquals(20, defaults.path("size").asInt());
        assertEquals(newer, defaults.path("items").path(0).path("id").asLong());

        // 超出范围的页没有流水线，total 照样是总数；页码再大也不出错。
        for (String page : List.of(String.valueOf(count + 1), String.valueOf(Integer.MAX_VALUE))) {
            JsonNode pastTheEnd =
                getJson(get("/api/pipelines").param("size", "100").param("page", page));
            assertEquals(List.of(), ids(pastTheEnd), page);
            assertEquals(count, pastTheEnd.path("total").asLong(), page);
        }
    }

    /**
     * 两个 Stage、三条 Job 链、一个部署 Job 的 ARTIFACT 流水线：带着制品库和上传名，数量都对。VOLCANO 流水线
     * 没有 originInfo，响应里也找不到它的 AK/SK。
     */
    @Test
    void describesEachPipelineWithItsOriginAndCounts() throws Exception {
        String deployUUID =
            createDeployPipelineForUuid(
                stage(textJob("build")),
                stage(deployJob("order-service") + "," + textJob("verify"), textJob("notify")));
        Long deployPipeline = pipelineConfigDao.getPipelineConfigByPipelineUUID(deployUUID).getId();
        Long anyUpload = createArtifactPipeline(null);
        Long volcano = createVolcanoPipeline();

        JsonNode summary = summaryOf(deployPipeline);

        assertEquals(SUMMARY_FIELDS, fieldNames(summary));
        assertEquals(deployUUID, summary.path("uuid").asText());
        assertEquals("deploy-pipeline", summary.path("name").asText());
        assertEquals("ARTIFACT", summary.path("triggerOrigin").asText());
        assertEquals("MANUAL", summary.path("triggerMode").asText());
        assertEquals("ACCURATE", summary.path("triggerMatch").asText());
        assertEquals("", summary.path("branchPattern").asText());
        assertEquals(List.of("repositoryId", "uploadName"), fieldNames(summary.path("originInfo")));
        assertEquals(REPOSITORY_ID, summary.path("originInfo").path("repositoryId").asText());
        assertEquals(UPLOAD_NAME, summary.path("originInfo").path("uploadName").asText());
        assertEquals(2, summary.path("stageCount").asInt());
        assertEquals(4, summary.path("jobCount").asInt());
        assertEquals(1, summary.path("deployJobCount").asInt());
        assertTrue(summary.path("latestBuild").isNull());

        // 不限定上传名时是空字符串。
        assertEquals("", summaryOf(anyUpload).path("originInfo").path("uploadName").asText());

        JsonNode legacy = summaryOf(volcano);
        assertEquals("VOLCANO", legacy.path("triggerOrigin").asText());
        assertTrue(legacy.path("originInfo").isNull());
        assertEquals(1, legacy.path("stageCount").asInt());
        assertEquals(1, legacy.path("jobCount").asInt());
        assertEquals(0, legacy.path("deployJobCount").asInt());

        String list = getText(get("/api/pipelines").param("size", "100"));
        String detail = getText(get("/api/pipelines/{id}", volcano));
        for (String body : List.of(list, detail)) {
            assertFalse(body.contains("test-ak"), "the AK must not be returned");
            assertFalse(body.contains("test-sk"), "the SK must not be returned");
        }
    }

    /** 没有执行过时 latestBuild 是 null；执行了两次之后是后面那一次，内容与执行列表里的相同。 */
    @Test
    void theLatestBuildIsTheNewestBuildOfThePipeline() throws Exception {
        Long pipelineId = createArtifactPipeline(null);

        assertTrue(summaryOf(pipelineId).path("latestBuild").isNull());

        Long first = triggerBuild(pipelineId, null, selectedJson());
        Long second = triggerBuild(pipelineId, null, selectedJson());
        JsonNode latest = summaryOf(pipelineId).path("latestBuild");

        assertTrue(first < second);
        assertEquals(BUILD_FIELDS, fieldNames(latest));
        assertEquals(second, latest.path("id").asLong());
        assertEquals(pipelineId, latest.path("pipelineId").asLong());
        assertEquals("demo-pipeline", latest.path("pipelineName").asText());
        assertEquals("ARTIFACT", latest.path("triggerOrigin").asText());
        assertEquals("PENDING", latest.path("status").asText());
        assertEquals(0, latest.path("executionAttempt").asInt());
        assertEquals("MANUAL", latest.path("triggerKind").asText());
        assertFalse(latest.path("createdAt").isNull());
        assertTrue(latest.path("startedAt").isNull());
        assertTrue(latest.path("finishedAt").isNull());
        assertEquals(
            "order-service-1.8.2.jar", latest.path("artifact").path("artifactName").asText());
        assertTrue(latest.path("github").isNull());
        JsonNode listed =
            getJson(get("/pipeline-builds").param("pipelineId", pipelineId.toString()));
        assertEquals(listed.path("items").path(0), latest);
    }

    @Test
    void rejectsPagingParametersOutOfRange() throws Exception {
        for (String[] parameters :
            List.of(
                new String[] {"size", "101"},
                new String[] {"size", "0"},
                new String[] {"page", "0"},
                new String[] {"page", "x"})) {
            mockMvc
                .perform(get("/api/pipelines").param(parameters[0], parameters[1]))
                .andExpect(status().isBadRequest());
        }
    }

    // ---- GET /api/pipelines/{pipelineId} ----

    /** 详情里的 stageConfigs 与 GET /pipeline?uuid= 返回的完全相同。 */
    @Test
    void returnsAPipelineWithTheSameStagesAsGetPipeline() throws Exception {
        String pipelineUUID =
            createDeployPipelineForUuid(
                stage(textJob("build")),
                stage(deployJob("order-service") + "," + textJob("verify"), textJob("notify")));
        Long pipelineId = pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();

        JsonNode detail = getJson(get("/api/pipelines/{id}", pipelineId));
        JsonNode legacy = getJson(get("/pipeline").param("uuid", pipelineUUID));

        assertEquals(DETAIL_FIELDS, fieldNames(detail));
        assertEquals(pipelineId, detail.path("id").asLong());
        assertEquals(pipelineUUID, detail.path("uuid").asText());
        assertEquals("deploy-pipeline", detail.path("name").asText());
        assertEquals("ARTIFACT", detail.path("triggerOrigin").asText());
        assertEquals(REPOSITORY_ID, detail.path("originInfo").path("repositoryId").asText());
        assertEquals(2, detail.path("stageCount").asInt());
        assertEquals(4, detail.path("jobCount").asInt());
        assertEquals(1, detail.path("deployJobCount").asInt());
        assertEquals(legacy.path("stageConfigs"), detail.path("stageConfigs"));
        assertEquals(2, detail.path("stageConfigs").size());
        JsonNode deploy = detail.path("stageConfigs").path(1).path("jobs").path(0).path(0);
        assertEquals("order-service", deploy.path("name").asText());
        assertEquals("VOLCANO_DEPLOY", deploy.path("pluginType").asText());
        assertEquals(60, deploy.path("pluginRaw").path("timeoutSeconds").asInt());
    }

    /** Job 链按创建请求里的顺序排列，两个接口一样。 */
    @Test
    void chainsKeepTheOrderOfTheCreateRequest() throws Exception {
        String pipelineUUID =
            createDeployPipelineForUuid(
                stage(
                    textJob("first-a") + "," + textJob("first-b"),
                    textJob("second"),
                    textJob("third-a") + "," + textJob("third-b") + "," + textJob("third-c")));
        Long pipelineId = pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
        List<List<String>> expected =
            List.of(
                List.of("first-a", "first-b"),
                List.of("second"),
                List.of("third-a", "third-b", "third-c"));

        assertEquals(expected, chainNames(getJson(get("/api/pipelines/{id}", pipelineId))));
        assertEquals(expected, chainNames(getJson(get("/pipeline").param("uuid", pipelineUUID))));
    }

    @Test
    void answersNotFoundForAnUnknownPipeline() throws Exception {
        ResultActions result = mockMvc.perform(get("/api/pipelines/{id}", Long.MAX_VALUE));

        expectError(result, 404, "PIPELINE_NOT_FOUND");
        result.andExpect(
            jsonPath("$.message").value("Pipeline was not found: " + Long.MAX_VALUE));
        mockMvc.perform(get("/api/pipelines/abc")).andExpect(status().isBadRequest());
    }

    // ---- 工具 ----

    /** 流水线列表第一页（100 条）里的这条流水线；测试刚建的流水线总是在最前面。 */
    private JsonNode summaryOf(Long pipelineId) throws Exception {
        for (JsonNode item : getJson(get("/api/pipelines").param("size", "100")).path("items")) {
            if (item.path("id").asLong() == pipelineId) {
                return item;
            }
        }
        return fail("pipeline " + pipelineId + " is not on the first page");
    }

    private static List<List<String>> chainNames(JsonNode pipeline) {
        List<List<String>> chains = new ArrayList<>();
        for (JsonNode chain : pipeline.path("stageConfigs").path(0).path("jobs")) {
            List<String> names = new ArrayList<>();
            chain.forEach(job -> names.add(job.path("name").asText()));
            chains.add(names);
        }
        return chains;
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.path("items").forEach(item -> ids.add(item.path("id").asLong()));
        return ids;
    }

    private JsonNode getJson(MockHttpServletRequestBuilder request) throws Exception {
        JsonNode body = objectMapper.readTree(getText(request));
        assertNotNull(body);
        return body;
    }

    private String getText(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc
            .perform(request)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
