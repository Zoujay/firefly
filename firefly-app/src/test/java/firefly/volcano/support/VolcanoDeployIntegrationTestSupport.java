package firefly.volcano.support;

import static firefly.constant.KafkaConfiguration.JOB_TOPIC;
import static firefly.constant.KafkaConfiguration.PIPELINE_TOPIC;
import static firefly.constant.KafkaConfiguration.PLUGIN_TOPIC;
import static firefly.constant.KafkaConfiguration.STAGE_TOPIC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.support.ArtifactPipelineIntegrationTestSupport;
import firefly.constant.MessageCategory;
import firefly.service.messagecenter.KafkaMessageProcessingCoordinator;
import firefly.service.messagecenter.KafkaMessageStore;
import firefly.service.pluginbuild.impl.TextPluginRunner;
import firefly.volcano.dao.VolcanoDeployBuildDao;
import firefly.volcano.model.VolcanoDeployBuildEntity;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 部署插件集成测试的公共部分：在制品库的那一套（真实的 Controller、Service 和 MySQL，模拟的制品库
 * 服务）之上，加一个假的云助手。
 *
 * <p>这里没有 Kafka：{@link #processMessages()} 把 Outbox 里新增的消息依次交给真实的 Inbox 处理，
 * 一次构建因此从头走到尾。轮询间隔和查找窗口调短了；没有 AK/SK 时启动不校验它们的下限。
 */
@Import(FakeVolcanoEcsConfiguration.class)
@TestPropertySource(
    properties = {
        "firefly.volcano.deploy.poll-interval=20ms",
        "firefly.volcano.deploy.dispatch-lookup-window=60ms"
    })
public abstract class VolcanoDeployIntegrationTestSupport
    extends ArtifactPipelineIntegrationTestSupport {

    protected static final String INSTANCE_ID = "i-ycexample0000000000";
    protected static final String UPLOAD_NAME = "order-service";
    protected static final String ARTIFACT_NAME = "order-service-1.8.2.jar";

    /** 预签名地址里的签名：拿到它就能下载，不能出现在日志、数据库和响应里。 */
    protected static final String SIGNATURE = "X-Tos-Signature=4f0c1d7e9a2b";
    protected static final String DOWNLOAD_URL =
        "https://firefly-artifacts.tos.example.test/demo/" + ARTIFACT_NAME + "?" + SIGNATURE;

    @Autowired
    protected FakeVolcanoEcsClient ecs;

    @Autowired
    protected VolcanoDeployBuildDao deployBuildDao;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    private KafkaMessageStore kafkaMessageStore;

    @Autowired
    private KafkaMessageProcessingCoordinator processingCoordinator;

    @MockitoSpyBean
    protected TextPluginRunner textPluginRunner;

    private long lastOutboxId;

    private record OutboxMessage(long id, String topic, String messageUUID, String payload) {

    }

    @BeforeEach
    void startWithACleanSlate() {
        ecs.reset();
        lastOutboxId =
            jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(id), 0) FROM outbox_event", Long.class);
    }

    // ---- 流水线：每个 Stage 由几条 Job 链组成 ----

    /** 每个参数是一条 Job 链；链上有多个 Job 时用逗号连接。 */
    protected static String stage(String... jobChains) {
        return "[[" + String.join("], [", jobChains) + "]]";
    }

    protected static String textJob(String name) {
        return job(name, "TEXT", "{\"text\": \"hello-firefly\"}");
    }

    protected static String deployJob(String name) {
        return deployJob(name, pluginRaw(name));
    }

    protected static String deployJob(String name, String pluginRaw) {
        return job(name, "VOLCANO_DEPLOY", pluginRaw);
    }

    protected static String pluginRaw(String appName) {
        return """
            {
              "instanceId": "%s",
              "appName": "%s",
              "deployScript": "systemctl restart order-service\\r\\n",
              "timeoutSeconds": 60
            }
            """
            .formatted(INSTANCE_ID, appName);
    }

    private static String job(String name, String pluginType, String pluginRaw) {
        return """
            {"uuid": "%s", "name": "%s", "pluginType": "%s", "pluginRaw": %s}
            """
            .formatted(uuid64(), name, pluginType, pluginRaw);
    }

    protected static String deployPipelineBody(
        String pipelineUUID, String triggerOrigin, String originInfo, String... stages) {
        List<String> stageConfigs = new ArrayList<>();
        for (String stage : stages) {
            stageConfigs.add(
                "{\"uuid\": \"%s\", \"name\": \"demo-stage-%d\", \"jobConfigs\": %s}"
                    .formatted(uuid64(), stageConfigs.size(), stage));
        }
        return """
            {
              "uuid": "%s",
              "name": "deploy-pipeline",
              "triggerModel": "MANUAL",
              "triggerMatch": "ACCURATE",
              "triggerOrigin": "%s",
              "originInfo": %s,
              "stageConfigs": [%s]
            }
            """
            .formatted(pipelineUUID, triggerOrigin, originInfo, String.join(",", stageConfigs));
    }

    /** 创建一条由制品库触发的流水线，返回它的 UUID。 */
    protected String createDeployPipelineForUuid(String... stages) throws Exception {
        String pipelineUUID = uuid64();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        createPipeline(
                deployPipelineBody(
                    pipelineUUID, "ARTIFACT", originInfo(REPOSITORY_ID, UPLOAD_NAME), stages))
            .andExpect(status().isOk());

        artifactService.verify();
        artifactService.reset();
        return pipelineUUID;
    }

    /** 创建一条由制品库触发的流水线，选中 order-service-1.8.2.jar 执行一次，返回构建 ID。 */
    protected Long startDeployBuild(String... stages) throws Exception {
        String pipelineUUID = createDeployPipelineForUuid(stages);
        Long pipelineId = pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getId();
        return triggerBuild(pipelineId, UPLOAD_NAME, selectedJson());
    }

    /** 制品库服务会被要一次下载地址。 */
    protected void expectDownload() {
        artifactService.expect(
            HttpMethod.POST,
            downloadUrlPath(ARTIFACT_NAME),
            json(
                """
                {
                  "url": "%s",
                  "expiresAt": "2026-12-17T09:10:00Z",
                  "headers": {"If-Match": "\\"etag-1\\""}
                }
                """
                    .formatted(DOWNLOAD_URL)));
    }

    protected ResultActions retryBuild(Long pipelineBuildId) throws Exception {
        return mockMvc.perform(post("/pipeline-builds/{id}/retry", pipelineBuildId));
    }

    // ---- 消息 ----

    /**
     * 代替 Kafka，把 Outbox 里新增的消息依次处理完，包括处理过程中产生的。处理失败的消息留在 Inbox
     * 里等人工重试，和生产中一样。
     *
     * @return 处理失败的消息的 UUID
     */
    protected List<String> processMessages() {
        List<String> failed = new ArrayList<>();
        List<OutboxMessage> messages = newMessages();
        while (!messages.isEmpty()) {
            for (OutboxMessage message : messages) {
                lastOutboxId = message.id();
                MessageCategory category = archive(message);
                if (!processingCoordinator.process(category, message.messageUUID())) {
                    failed.add(message.messageUUID());
                }
            }
            messages = newMessages();
        }
        return failed;
    }

    /** 处理完全部消息，并且没有一条失败。 */
    protected void processMessagesSuccessfully() {
        assertEquals(List.of(), processMessages());
    }

    /** 人工重试一条 Job 消息。 */
    protected ResultActions retryJobMessage(String messageUUID) throws Exception {
        return mockMvc.perform(post("/admin/kafka-messages/JOB/{uuid}/retry", messageUUID));
    }

    private List<OutboxMessage> newMessages() {
        return jdbcTemplate.query(
            "SELECT id, topic, message_uuid, payload FROM outbox_event WHERE id > ? ORDER BY id",
            (row, number) ->
                new OutboxMessage(
                    row.getLong("id"),
                    row.getString("topic"),
                    row.getString("message_uuid"),
                    row.getString("payload")),
            lastOutboxId);
    }

    private MessageCategory archive(OutboxMessage message) {
        List<ConsumerRecord<String, String>> records =
            List.of(
                new ConsumerRecord<>(
                    message.topic(), 0, message.id(), message.messageUUID(), message.payload()));
        switch (message.topic()) {
            case PIPELINE_TOPIC -> {
                kafkaMessageStore.savePipelineMessages(records);
                return MessageCategory.PIPELINE;
            }
            case STAGE_TOPIC -> {
                kafkaMessageStore.saveStageMessages(records);
                return MessageCategory.STAGE;
            }
            case JOB_TOPIC -> {
                kafkaMessageStore.saveJobMessages(records);
                return MessageCategory.JOB;
            }
            case PLUGIN_TOPIC -> {
                kafkaMessageStore.savePluginMessages(records);
                return MessageCategory.PLUGIN;
            }
            default -> throw new IllegalStateException("unexpected topic " + message.topic());
        }
    }

    // ---- 数据库里的状态 ----

    /** 构建的状态和当前的尝试，例如 SUCCESS/0。 */
    protected String pipelineState(Long pipelineBuildId) {
        return jdbcTemplate.queryForObject(
            "SELECT CONCAT(pipeline_status, '/', execution_attempt) FROM pipeline_build"
                + " WHERE id = ?",
            String.class,
            pipelineBuildId);
    }

    /** 各个 Stage 的状态和尝试，按名称排序。 */
    protected Map<String, String> stageStates(Long pipelineBuildId) {
        return states(
            """
            SELECT c.stage_name, CONCAT(b.stage_status, '/', b.execution_attempt)
              FROM stage_build b JOIN stage_config c ON c.id = b.stage_id
             WHERE b.pipeline_build_id = ?
            """,
            pipelineBuildId);
    }

    /** 各个 Job 的状态和尝试，按名称排序。 */
    protected Map<String, String> jobStates(Long pipelineBuildId) {
        return states(
            """
            SELECT c.job_name, CONCAT(b.job_status, '/', b.execution_attempt)
              FROM job_build b
              JOIN job_config c ON c.id = b.job_id
              JOIN stage_build s ON s.id = b.stage_build_id
             WHERE s.pipeline_build_id = ?
            """,
            pipelineBuildId);
    }

    private Map<String, String> states(String sql, Long pipelineBuildId) {
        Map<String, String> states = new TreeMap<>();
        jdbcTemplate.query(
            sql, row -> {
                states.put(row.getString(1), row.getString(2));
            }, pipelineBuildId);
        return states;
    }

    /** 一次构建的部署记录，同一个 Job 的排在一起，最近的尝试在前。 */
    protected List<VolcanoDeployBuildEntity> deployments(Long pipelineBuildId) {
        return deployBuildDao.findByPipelineBuildIdOrderByJobBuildIdAscExecutionAttemptDesc(
            pipelineBuildId);
    }

    /** 只有一条部署记录。 */
    protected VolcanoDeployBuildEntity onlyDeployment(Long pipelineBuildId) {
        List<VolcanoDeployBuildEntity> deployments = deployments(pipelineBuildId);
        assertEquals(1, deployments.size(), deployments.toString());
        return deployments.getFirst();
    }

    /** 可能存下消息和命令输出的表里，都没有预签名地址的签名。 */
    protected void assertSignatureIsNotStored() {
        for (String column :
            List.of(
                "volcano_deploy_build.command_output",
                "volcano_deploy_build.error_message",
                "volcano_deploy_build.provider_error_message",
                "outbox_event.payload",
                "job_message.payload",
                "job_message.last_error",
                "plugin_message.payload",
                "plugin_message.last_error")) {
            String[] parts = column.split("\\.");
            Long count =
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + parts[0] + " WHERE " + parts[1] + " LIKE ?",
                    Long.class,
                    "%X-Tos-Signature%");
            assertEquals(0L, count, column);
        }
    }

    protected static void assertNoSignature(String text) {
        assertFalse(text.contains("X-Tos-Signature"), "the download URL leaked");
    }
}
