package firefly.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.github.config.GitHubProcessingProperties;
import firefly.github.dao.GitHubDeliveryPipelineRepository;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.dao.GitHubWebhookDeliveryRepository;
import firefly.github.model.GitHubDeliveryPipelineEntity;
import firefly.github.model.GitHubDeliveryPipelineStatus;
import firefly.github.model.GitHubDeliveryStatus;
import firefly.github.model.GitHubTriggerConfigEntity;
import firefly.github.model.GitHubWebhookDeliveryEntity;
import firefly.github.service.GitHubDeliveryStateService;
import firefly.github.service.GitHubWebhookProcessingService;
import firefly.model.pipeline.PipelineModel;
import firefly.service.trigger.TriggerCenter;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 通过真实的处理服务和数据库证明：一个 Delivery 命中同一个仓库的多条 Pipeline 时，
 * 其中一条触发失败不会挡住其余的；重试只补上失败的那条，已经成功的不会再创建 Build。
 *
 * <p>修复之前，失败的那条会让循环直接中断，排在它后面的 Pipeline 在这次以及之后的
 * 每一次重试里都不会被触发。
 */
@FireflyIntegrationTest
class GitHubDeliveryPipelineIsolationIntegrationTests {

    private static final String PUSH_TO_MAIN =
        """
            {
              "ref": "refs/heads/main",
              "after": "abc123",
              "deleted": false,
              "repository": {
                "id": 42,
                "full_name": "acme/repo",
                "html_url": "https://github.com/acme/repo",
                "clone_url": "https://github.com/acme/repo.git"
              },
              "sender": {"id": 7, "login": "octocat"}
            }
            """;

    @Autowired
    private GitHubWebhookProcessingService processingService;

    @Autowired
    private GitHubDeliveryStateService stateService;

    @Autowired
    private GitHubProcessingProperties processingProperties;

    @Autowired
    private GitHubWebhookDeliveryRepository deliveryRepository;

    @Autowired
    private GitHubDeliveryPipelineRepository deliveryPipelineRepository;

    @Autowired
    private GitHubTriggerConfigRepository triggerConfigRepository;

    @Autowired
    private IPipelineConfigDao pipelineConfigDao;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private TriggerCenter triggerCenter;

    // Build 创建后会向 Kafka 发布启动消息；这个测试没有 Kafka，也不关心这一步。
    @MockitoBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    private long subscriptionId;
    private PipelineModel first;
    private PipelineModel failing;
    private PipelineModel last;

    @BeforeEach
    void setUp() {
        doReturn(CompletableFuture.completedFuture(null))
            .when(kafkaTemplate)
            .send(anyString(), anyString(), any());
        // 每个测试用自己的订阅，避免和共用同一个数据库的其他测试互相影响。
        subscriptionId = ThreadLocalRandom.current().nextLong(1_000_000_000L, Long.MAX_VALUE);
        first = pipelineOnTheSubscription("isolation-first");
        failing = pipelineOnTheSubscription("isolation-failing");
        last = pipelineOnTheSubscription("isolation-last");
        doThrow(new IllegalStateException("boom"))
            .when(triggerCenter)
            .dispatch(
                argThat(
                    message ->
                        message != null && failing.getId().equals(message.getPipelineID())));
    }

    @Test
    void triggersTheOtherPipelinesAndRetriesOnlyTheFailedOne() {
        String deliveryId = receivedDelivery(0);

        IllegalStateException failure =
            assertThrows(IllegalStateException.class, () -> processingService.process(deliveryId));

        String error =
            "Failed to trigger 1 of 3 matched pipelines: pipeline " + failing.getId() + ": boom";
        assertEquals(error, failure.getMessage());
        GitHubWebhookDeliveryEntity delivery = delivery(deliveryId);
        assertEquals(GitHubDeliveryStatus.RETRYABLE, delivery.getStatus());
        assertEquals(error, delivery.getLastError());
        Long firstBuildId = assertTriggeredOnce(deliveryId, first, 1);
        Long lastBuildId = assertTriggeredOnce(deliveryId, last, 1);
        GitHubDeliveryPipelineEntity failed = deliveryPipeline(deliveryId, failing);
        assertEquals(GitHubDeliveryPipelineStatus.RETRYABLE, failed.getStatus());
        assertEquals(1, failed.getProcessingAttempt());
        assertEquals("boom", failed.getLastError());
        assertNull(failed.getPipelineBuildId());
        // 失败的那条在自己的事务里整体回滚，没有留下 Build。
        assertEquals(0, buildCount(failing));

        // 故障排除后重试这个 Delivery。
        Mockito.reset(triggerCenter);
        stateService.requestRetry(deliveryId);
        processingService.process(deliveryId);

        delivery = delivery(deliveryId);
        assertEquals(GitHubDeliveryStatus.SUCCESS, delivery.getStatus());
        assertEquals("", delivery.getLastError());
        assertNotNull(assertTriggeredOnce(deliveryId, failing, 2));
        // 第一次已经成功的两条没有被再次触发。
        assertEquals(firstBuildId, assertTriggeredOnce(deliveryId, first, 1));
        assertEquals(lastBuildId, assertTriggeredOnce(deliveryId, last, 1));
    }

    @Test
    void marksTheFailedPipelineDeadWithItsDeliveryAndAManualRetryStillRunsIt() {
        // 这是最后一次自动尝试。
        String deliveryId = receivedDelivery(processingProperties.getMaxAttempts() - 1);

        assertThrows(IllegalStateException.class, () -> processingService.process(deliveryId));

        assertEquals(GitHubDeliveryStatus.DEAD, delivery(deliveryId).getStatus());
        assertEquals(
            GitHubDeliveryPipelineStatus.DEAD, deliveryPipeline(deliveryId, failing).getStatus());
        assertTriggeredOnce(deliveryId, first, 1);
        assertTriggeredOnce(deliveryId, last, 1);

        Mockito.reset(triggerCenter);
        stateService.requestRetry(deliveryId);
        processingService.process(deliveryId);

        assertEquals(GitHubDeliveryStatus.SUCCESS, delivery(deliveryId).getStatus());
        assertTriggeredOnce(deliveryId, failing, 2);
        assertTriggeredOnce(deliveryId, first, 1);
        assertTriggeredOnce(deliveryId, last, 1);
    }

    /** 断言这条 Pipeline 被这个 Delivery 成功触发，并且总共只有一个 Build；返回 Build ID。 */
    private Long assertTriggeredOnce(String deliveryId, PipelineModel pipeline, int attempts) {
        GitHubDeliveryPipelineEntity deliveryPipeline = deliveryPipeline(deliveryId, pipeline);
        assertEquals(GitHubDeliveryPipelineStatus.SUCCESS, deliveryPipeline.getStatus());
        assertEquals(attempts, deliveryPipeline.getProcessingAttempt());
        assertEquals("", deliveryPipeline.getLastError());
        assertNotNull(deliveryPipeline.getPipelineBuildId());
        assertEquals(1, buildCount(pipeline));
        return deliveryPipeline.getPipelineBuildId();
    }

    private int buildCount(PipelineModel pipeline) {
        return jdbcTemplate.queryForObject(
            "select count(*) from pipeline_build where pipeline_id = ?",
            Integer.class,
            pipeline.getId());
    }

    private GitHubWebhookDeliveryEntity delivery(String deliveryId) {
        return deliveryRepository.findByDeliveryId(deliveryId).orElseThrow();
    }

    private GitHubDeliveryPipelineEntity deliveryPipeline(
        String deliveryId, PipelineModel pipeline) {
        return deliveryPipelineRepository
            .findByDeliveryIdAndPipelineId(deliveryId, pipeline.getId())
            .orElseThrow();
    }

    /** 一条监听 main 分支 push、挂在本测试订阅上的 GitHub 自动触发 Pipeline。 */
    private PipelineModel pipelineOnTheSubscription(String name) {
        PipelineModel pipeline =
            pipelineConfigDao.save(
                new PipelineModel()
                    .setPipelineUUID(
                        (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""))
                    .setPipelineName(name)
                    .setTriggerMode(TriggerModel.AUTOMATIC)
                    .setTriggerMatch(TriggerMatch.ACCURATE)
                    .setTriggerOrigin(TriggerOrigin.GITHUB)
                    .setBranchPattern("main"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        triggerConfigRepository.save(
            new GitHubTriggerConfigEntity()
                .setPipelineId(pipeline.getId())
                .setSubscriptionId(subscriptionId)
                .setEnabled(true)
                .setDisabledReason("")
                .setEvents("[\"push\"]")
                .setPullRequestActions("[]")
                .setIgnoreDeletePush(true)
                .setCreatedAt(now)
                .setUpdatedAt(now));
        return pipeline;
    }

    /** 一个已经入库、等待处理的 push Delivery；processingAttempt 是之前已经处理过的次数。 */
    private String receivedDelivery(int processingAttempt) {
        String deliveryId = UUID.randomUUID().toString();
        deliveryRepository.save(
            new GitHubWebhookDeliveryEntity()
                .setDeliveryId(deliveryId)
                .setSubscriptionId(subscriptionId)
                .setEventType("push")
                .setRepositoryId(42L)
                .setPayload(PUSH_TO_MAIN)
                .setStatus(GitHubDeliveryStatus.RECEIVED)
                .setProcessingAttempt(processingAttempt)
                .setProcessorId("")
                .setLastError("")
                .setReceivedAt(LocalDateTime.now(ZoneOffset.UTC)));
        return deliveryId;
    }
}
