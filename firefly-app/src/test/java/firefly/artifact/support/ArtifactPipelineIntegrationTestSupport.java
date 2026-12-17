package firefly.artifact.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.dao.ArtifactTriggerConfigDao;
import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.constant.PluginType;
import firefly.constant.TriggerOrigin;
import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.service.outbox.OutboxPublisher;
import firefly.service.pluginbuild.IPluginBuild;
import firefly.service.pluginconfig.IPluginConfig;
import firefly.service.pluginparser.PluginServiceParser;
import firefly.service.triggerorigin.ITriggerOrigin;
import firefly.service.triggerorigin.OriginCenter;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 流水线服务这一侧与制品有关的集成测试的公共部分：真实的 Controller、Service 和 MySQL，加一个
 * 模拟的制品库服务。
 *
 * <ul>
 *   <li>N（firefly.artifact.trigger.selectable-limit）在这里设成 7 而不是默认的 100，这样测试能
 *       说明带给制品库服务的确实是配置里的值。
 *   <li>OutboxPublisher 是假的：建单事务照常把事件写进 Outbox，但不会真的发往 Kafka。
 *   <li>没有另加配置的子类共用一个 Spring 上下文和一个数据库，所以各个测试用随机的 UUID，并且比较
 *       的是操作前后的行数，而不是假设表是空的。子类不能加 {@code @Transactional}：那样会让测试方法
 *       包在事务里，"调用制品库服务时没有事务"就无从验证了。
 *   <li>PluginServiceParser 和 OriginCenter 的注册表是静态的，里面放的是最后一个启动的 Spring
 *       上下文的 Bean，而每个上下文连接的是各自的数据库。这里用到的可能是更早启动的上下文，所以
 *       每个测试之前换成它的 Bean，测试之后再换回去。
 * </ul>
 */
@FireflyIntegrationTest
@AutoConfigureMockMvc
@Import(MockArtifactServiceConfiguration.class)
@TestPropertySource(properties = "firefly.artifact.trigger.selectable-limit=7")
public abstract class ArtifactPipelineIntegrationTestSupport {

    /** 测试里配置的 N。 */
    protected static final int LIMIT = 7;

    protected static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    protected static final String REPOSITORY_PATH = "/api/artifacts/repositories/" + REPOSITORY_ID;
    protected static final String INTERNAL_PATH =
        "/internal/artifacts/repositories/" + REPOSITORY_ID;
    protected static final String SHA256 =
        "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
    protected static final long SIZE = 48_211_736L;

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected MockArtifactService artifactService;

    @Autowired
    protected IPipelineConfigDao pipelineConfigDao;

    @Autowired
    protected ArtifactTriggerConfigDao triggerConfigDao;

    @Autowired
    protected ArtifactTriggerDao artifactTriggerDao;

    @Autowired
    private List<IPluginConfig> pluginConfigs;

    @Autowired
    private List<IPluginBuild> pluginBuilds;

    @Autowired
    private List<ITriggerOrigin> triggerOrigins;

    @MockitoBean
    protected OutboxPublisher outboxPublisher;

    private final Map<PluginType, IPluginConfig> previousPluginConfigs = new HashMap<>();
    private final Map<PluginType, IPluginBuild> previousPluginBuilds = new HashMap<>();
    private final Map<TriggerOrigin, ITriggerOrigin> previousTriggerOrigins = new HashMap<>();

    @BeforeEach
    protected void resetArtifactService() {
        artifactService.reset();
    }

    @BeforeEach
    void useTheBeansOfThisContext() {
        previousPluginConfigs.putAll(PluginServiceParser.PLUGIN_MAP);
        previousPluginBuilds.putAll(PluginServiceParser.PLUGIN_BUILD_MAP);
        previousTriggerOrigins.putAll(OriginCenter.TriggerOriginMap);
        pluginConfigs.forEach(
            plugin -> PluginServiceParser.PLUGIN_MAP.put(plugin.getPluginType(), plugin));
        pluginBuilds.forEach(
            plugin -> PluginServiceParser.PLUGIN_BUILD_MAP.put(plugin.getPluginType(), plugin));
        triggerOrigins.forEach(
            origin -> OriginCenter.TriggerOriginMap.put(origin.getTriggerOrigin(), origin));
    }

    @AfterEach
    void restoreThePreviousBeans() {
        PluginServiceParser.PLUGIN_MAP.putAll(previousPluginConfigs);
        PluginServiceParser.PLUGIN_BUILD_MAP.putAll(previousPluginBuilds);
        OriginCenter.TriggerOriginMap.putAll(previousTriggerOrigins);
    }

    // ---- 创建流水线 ----

    protected ResultActions createPipeline(String body) throws Exception {
        return mockMvc.perform(
            post("/create/pipeline").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /**
     * 创建一条 ARTIFACT 触发源的流水线，返回它的 ID。制品库服务在这期间被问到一次制品库；返回时
     * 模拟的制品库服务已经清空，子类可以直接声明自己的期望。
     *
     * @param uploadName 限定的上传名；null 表示不限定
     */
    protected Long createArtifactPipeline(String uploadName) throws Exception {
        String pipelineUUID = uuid64();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        createPipeline(
                pipelineBody(
                    pipelineUUID, "ARTIFACT", "MANUAL", originInfo(REPOSITORY_ID, uploadName)))
            .andExpect(status().isOk());

        artifactService.verify();
        artifactService.reset();
        return pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
    }

    /** 创建一条 VOLCANO 触发源的流水线，返回它的 ID。它用不到制品库服务。 */
    protected Long createVolcanoPipeline() throws Exception {
        String pipelineUUID = uuid64();

        createPipeline(
                pipelineBody(
                    pipelineUUID,
                    "VOLCANO",
                    "MANUAL",
                    "{\"ak\": \"test-ak\", \"sk\": \"test-sk\"}"))
            .andExpect(status().isOk());

        return pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
    }

    protected static String pipelineBody(
        String pipelineUUID, String triggerOrigin, String triggerModel, String originInfo) {
        return pipelineBody(pipelineUUID, triggerOrigin, triggerModel, originInfo, "");
    }

    /**
     * 创建流水线的请求：一个 Stage，里面一个 TEXT Job。
     *
     * @param originInfo originInfo 的 JSON 文本
     * @param extraField 要追加的一个字段（末尾带逗号），空字符串表示不追加
     */
    protected static String pipelineBody(
        String pipelineUUID,
        String triggerOrigin,
        String triggerModel,
        String originInfo,
        String extraField) {
        return """
            {
              "uuid": "%s",
              "name": "demo-pipeline",
              "triggerModel": "%s",
              "triggerMatch": "ACCURATE",
              "triggerOrigin": "%s",
              %s
              "originInfo": %s,
              "stageConfigs": [{
                "uuid": "%s",
                "name": "demo-stage-one",
                "jobConfigs": [[{
                  "uuid": "%s",
                  "name": "demo-job-one",
                  "pluginType": "TEXT",
                  "pluginRaw": {"text": "hello-firefly"}
                }]]
              }]
            }
            """
            .formatted(
                pipelineUUID,
                triggerModel,
                triggerOrigin,
                extraField,
                originInfo,
                uuid64(),
                uuid64());
    }

    protected static String originInfo(String repositoryId, String uploadName) {
        return uploadName == null
            ? "{\"repositoryId\": \"" + repositoryId + "\"}"
            : "{\"repositoryId\": \""
                + repositoryId
                + "\", \"uploadName\": \""
                + uploadName
                + "\"}";
    }

    // ---- 手动执行 ----

    /**
     * 发起一次手动执行。
     *
     * @param triggerInput triggerInput 的 JSON 文本；null 表示请求里不带这个字段
     */
    protected ResultActions trigger(Long pipelineId, String triggerOrigin, String triggerInput)
        throws Exception {
        String triggerInputField =
            triggerInput == null ? "" : ", \"triggerInput\": " + triggerInput;
        String body =
            """
            {
              "pipelineId": %d,
              "uuid": "%s",
              "triggerModel": "MANUAL",
              "triggerMatch": "ACCURATE",
              "triggerOrigin": "%s"%s
            }
            """
                .formatted(pipelineId, uuid64(), triggerOrigin, triggerInputField);
        return mockMvc.perform(
            post("/manual_trigger/pipeline").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    protected static String selection(String artifactName) {
        return "{\"artifactName\": \"" + artifactName + "\"}";
    }

    /**
     * 选中一个制品并触发一次构建，返回构建 ID。制品库服务在这期间被问到一次"所选制品"；返回时
     * 模拟的制品库服务已经清空。
     */
    protected Long triggerBuild(Long pipelineId, String uploadName, String selectedJson)
        throws Exception {
        String artifactName = artifactNameOf(selectedJson);
        artifactService.expect(
            HttpMethod.GET, selectedPath(artifactName, uploadName), json(selectedJson));

        MvcResult result =
            trigger(pipelineId, "ARTIFACT", selection(artifactName))
                .andExpect(status().isOk())
                .andReturn();

        artifactService.verify();
        artifactService.reset();
        return Long.valueOf(result.getResponse().getContentAsString());
    }

    // ---- 模拟的制品库服务：路径和响应 ----

    /** "所选制品"接口的路径和查询串。uploadName 为 null 表示流水线没有限定上传名。 */
    protected static String selectedPath(String artifactName, String uploadName) {
        return INTERNAL_PATH
            + "/selectable-artifacts/"
            + artifactName
            + "?limit="
            + LIMIT
            + (uploadName == null ? "" : "&uploadName=" + uploadName);
    }

    protected static String downloadUrlPath(String artifactName) {
        return INTERNAL_PATH + "/artifacts/" + artifactName + "/download-url";
    }

    protected static String repositoryJson(String status) {
        return """
            {
              "id": "%s",
              "name": "demo",
              "type": "JAVA",
              "description": "",
              "storageType": "TOS",
              "bucket": "firefly-artifacts",
              "status": "%s",
              "createdAt": "2026-12-08T08:00:00Z"
            }
            """
            .formatted(REPOSITORY_ID, status);
    }

    /** "所选制品"接口的响应：order-service-1.8.2.jar，一个正式版本。 */
    protected static String selectedJson() {
        return selectedJson(
            "order-service-1.8.2.jar", "order-service", "1.8.2", "jar", false, SIZE, SHA256);
    }

    protected static String selectedJson(
        String artifactName,
        String uploadName,
        String version,
        String extension,
        boolean snapshot,
        long sizeBytes,
        String sha256) {
        return """
            {
              "repository": {"id": "%s", "name": "demo", "type": "JAVA"},
              "artifactName": "%s",
              "uploadName": "%s",
              "version": "%s",
              "extension": "%s",
              "snapshot": %s,
              "sizeBytes": %d,
              "sha256": "%s",
              "uploadedAt": "2026-12-08T07:30:00.123456Z"
            }
            """
            .formatted(
                REPOSITORY_ID, artifactName, uploadName, version, extension, snapshot, sizeBytes,
                sha256);
    }

    protected static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    /** 制品库服务自己返回的错误：带错误码。 */
    protected static ResponseCreator error(int status, String code, String message) {
        return withStatus(HttpStatus.valueOf(status))
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                """
                {"code": "%s", "message": "%s", "timestamp": "2026-12-08T08:00:00Z"}
                """
                    .formatted(code, message));
    }

    /**
     * 制品库服务不可用的三种表现：连不上、迟迟不响应、响应里没有错误码（例如网关返回的 502）。
     * 给 {@code @MethodSource("unavailable")} 用。
     */
    protected static Stream<Arguments> unavailable() {
        return Stream.of(
            Arguments.of(
                Named.of(
                    "connection refused",
                    withException(new ConnectException("Connection refused")))),
            Arguments.of(
                Named.of(
                    "read timeout", withException(new SocketTimeoutException("Read timed out")))),
            Arguments.of(
                Named.of(
                    "502 without an error code",
                    withStatus(HttpStatus.BAD_GATEWAY)
                        .contentType(MediaType.TEXT_HTML)
                        .body("<html><body>Bad Gateway</body></html>"))));
    }

    // ---- 断言 ----

    /** 响应是统一的错误结构，状态码和错误码符合预期。 */
    protected static void expectError(ResultActions result, int status, String code)
        throws Exception {
        result
            .andExpect(status().is(status))
            .andExpect(jsonPath("$.code").value(code))
            .andExpect(jsonPath("$.message").isNotEmpty())
            .andExpect(jsonPath("$.timestamp").exists());
    }

    /** 没有留下任何记录：各张表的行数和操作之前一样。 */
    protected void assertNothingWritten(Map<String, Long> before) {
        assertEquals(before, artifactService.rowCounts());
    }

    /**
     * 只多出了这些行：added 是各张表新增的行数，没有列出的表行数不变。
     */
    protected void assertRowsAdded(Map<String, Long> before, Map<String, Long> added) {
        Map<String, Long> expected = new LinkedHashMap<>(before);
        added.forEach((table, count) -> expected.merge(table, count, Long::sum));
        assertEquals(expected, artifactService.rowCounts());
    }

    /** 制品库服务一次都没有被调用。 */
    protected void assertArtifactServiceNotCalled() {
        assertTrue(artifactService.calls().isEmpty(), artifactService.calls().toString());
    }

    /**
     * 制品库服务恰好被调用了一次；那一刻调用线程上没有数据库事务，并且还什么都没有写——也就是说，
     * 调用发生在事务开始之前，而不是事务里面或者提交之后。
     */
    protected MockArtifactService.Call assertCalledOnceBeforeAnyWrite(Map<String, Long> before) {
        artifactService.verify();
        assertEquals(1, artifactService.calls().size(), artifactService.calls().toString());
        MockArtifactService.Call call = artifactService.calls().get(0);
        assertFalse(
            call.transactionBound(), "the artifact service was called inside a transaction");
        assertEquals(before, call.rowCounts());
        return call;
    }

    /** 64 个字符的随机 UUID。 */
    protected static String uuid64() {
        return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
    }

    private static String artifactNameOf(String selectedJson) {
        String marker = "\"artifactName\": \"";
        int start = selectedJson.indexOf(marker) + marker.length();
        return selectedJson.substring(start, selectedJson.indexOf('"', start));
    }
}
