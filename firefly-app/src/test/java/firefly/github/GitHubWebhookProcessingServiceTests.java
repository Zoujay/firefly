package firefly.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.dao.GitHubWebhookDeliveryRepository;
import firefly.github.model.GitHubDeliveryPipelineStatus;
import firefly.github.model.GitHubDeliveryStatus;
import firefly.github.model.GitHubTriggerConfigEntity;
import firefly.github.model.GitHubWebhookDeliveryEntity;
import firefly.github.service.GitHubDeliveryStateService;
import firefly.github.service.GitHubPipelineInvocationService;
import firefly.github.service.GitHubTriggerMatcher;
import firefly.github.service.GitHubWebhookProcessingService;
import firefly.github.webhook.GitHubWebhookEventParser;
import firefly.model.pipeline.PipelineModel;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class GitHubWebhookProcessingServiceTests {

    private static final String DELIVERY_ID = "11111111-1111-1111-1111-111111111111";
    private static final long SUBSCRIPTION_ID = 9L;

    @Mock
    private GitHubWebhookDeliveryRepository deliveryRepository;

    @Mock
    private GitHubTriggerConfigRepository triggerConfigRepository;

    @Mock
    private IPipelineConfigDao pipelineConfigDao;

    @Mock
    private GitHubTriggerMatcher triggerMatcher;

    @Mock
    private GitHubPipelineInvocationService invocationService;

    @Mock
    private GitHubDeliveryStateService stateService;

    private final GitHubWebhookDeliveryEntity delivery =
        new GitHubWebhookDeliveryEntity()
            .setDeliveryId(DELIVERY_ID)
            .setSubscriptionId(SUBSCRIPTION_ID)
            .setEventType("push")
            .setPayload(
                """
                    {"ref":"refs/heads/main","after":"abc123","repository":{"id":42}}
                    """)
            .setProcessingAttempt(1)
            .setReceivedAt(LocalDateTime.of(2026, 8, 16, 0, 0));

    private GitHubWebhookProcessingService service;

    @BeforeEach
    void setUp() {
        service =
            new GitHubWebhookProcessingService(
                deliveryRepository,
                triggerConfigRepository,
                pipelineConfigDao,
                new GitHubWebhookEventParser(new ObjectMapper()),
                triggerMatcher,
                invocationService,
                stateService);
        when(stateService.claim(eq(DELIVERY_ID), anyString())).thenReturn(true);
        when(deliveryRepository.findByDeliveryId(DELIVERY_ID)).thenReturn(Optional.of(delivery));
    }

    @Test
    void keepsTriggeringTheOtherPipelinesWhenOneFails() {
        List<PipelineModel> pipelines = givenMatchingPipelines(1L, 2L, 3L);
        givenInvocationFails(pipelines.get(1), new IllegalStateException("boom"));

        IllegalStateException failure =
            assertThrows(IllegalStateException.class, () -> service.process(DELIVERY_ID));

        assertEquals(
            "Failed to trigger 1 of 3 matched pipelines: pipeline 2: boom", failure.getMessage());
        InOrder order = inOrder(invocationService);
        order.verify(invocationService).invoke(any(), same(pipelines.get(0)));
        order.verify(invocationService).invoke(any(), same(pipelines.get(1)));
        order.verify(invocationService)
            .recordFailure(DELIVERY_ID, 2L, GitHubDeliveryPipelineStatus.RETRYABLE, "boom");
        order.verify(invocationService).invoke(any(), same(pipelines.get(2)));
        verify(stateService)
            .finish(
                eq(DELIVERY_ID),
                anyString(),
                eq(GitHubDeliveryStatus.RETRYABLE),
                eq(failure.getMessage()));
        verify(stateService, never())
            .finish(any(), any(), eq(GitHubDeliveryStatus.SUCCESS), any());
    }

    @Test
    void reportsEveryFailedPipelineOfTheDelivery() {
        List<PipelineModel> pipelines = givenMatchingPipelines(1L, 2L, 3L);
        IllegalStateException first = new IllegalStateException("first failure");
        // 没有 message 的异常用类名描述。
        NullPointerException third = new NullPointerException();
        givenInvocationFails(pipelines.get(0), first);
        givenInvocationFails(pipelines.get(2), third);

        IllegalStateException failure =
            assertThrows(IllegalStateException.class, () -> service.process(DELIVERY_ID));

        assertEquals(
            "Failed to trigger 2 of 3 matched pipelines: "
                + "pipeline 1: first failure; pipeline 3: NullPointerException",
            failure.getMessage());
        assertSame(first, failure.getCause());
        assertEquals(List.of(third), List.of(failure.getSuppressed()));
        verify(invocationService).invoke(any(), same(pipelines.get(1)));
        verify(invocationService)
            .recordFailure(
                DELIVERY_ID, 1L, GitHubDeliveryPipelineStatus.RETRYABLE, "first failure");
        verify(invocationService)
            .recordFailure(
                DELIVERY_ID, 3L, GitHubDeliveryPipelineStatus.RETRYABLE, "NullPointerException");
    }

    @Test
    void marksTheFailedPipelineDeadOnTheLastAttempt() {
        List<PipelineModel> pipelines = givenMatchingPipelines(1L);
        givenInvocationFails(pipelines.get(0), new IllegalStateException("boom"));
        when(stateService.isLastAttempt(delivery)).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> service.process(DELIVERY_ID));

        verify(invocationService)
            .recordFailure(DELIVERY_ID, 1L, GitHubDeliveryPipelineStatus.DEAD, "boom");
    }

    @Test
    void keepsGoingWhenTheFailureCannotBeRecorded() {
        List<PipelineModel> pipelines = givenMatchingPipelines(1L, 2L);
        givenInvocationFails(pipelines.get(0), new IllegalStateException("boom"));
        doThrow(new IllegalStateException("database is down"))
            .when(invocationService)
            .recordFailure(any(), any(), any(), any());

        IllegalStateException failure =
            assertThrows(IllegalStateException.class, () -> service.process(DELIVERY_ID));

        assertEquals(
            "Failed to trigger 1 of 2 matched pipelines: pipeline 1: boom", failure.getMessage());
        verify(invocationService).invoke(any(), same(pipelines.get(1)));
        verify(stateService)
            .finish(
                eq(DELIVERY_ID),
                anyString(),
                eq(GitHubDeliveryStatus.RETRYABLE),
                eq(failure.getMessage()));
    }

    @Test
    void finishesAsSuccessWhenEveryPipelineIsTriggered() {
        List<PipelineModel> pipelines = givenMatchingPipelines(1L, 2L);

        service.process(DELIVERY_ID);

        verify(invocationService).invoke(any(), same(pipelines.get(0)));
        verify(invocationService).invoke(any(), same(pipelines.get(1)));
        verify(invocationService, never()).recordFailure(any(), any(), any(), any());
        verify(stateService)
            .finish(eq(DELIVERY_ID), anyString(), eq(GitHubDeliveryStatus.SUCCESS), eq(""));
    }

    @Test
    void finishesAsIgnoredWhenNoPipelineMatches() {
        givenPipelines(1L, 2L);

        service.process(DELIVERY_ID);

        verify(invocationService, never()).invoke(any(), any());
        verify(stateService)
            .finish(eq(DELIVERY_ID), anyString(), eq(GitHubDeliveryStatus.IGNORED), eq(""));
    }

    /** 让这条 Pipeline 的触发抛出异常，其余 Pipeline 的触发不受影响。 */
    private void givenInvocationFails(PipelineModel pipeline, RuntimeException exception) {
        // 必须是 lenient：严格模式下，用另一条 Pipeline 调用同一个方法会被 Mockito
        // 当成桩的参数写错了而抛出异常，等于让每条 Pipeline 都失败。
        lenient().doThrow(exception).when(invocationService).invoke(any(), same(pipeline));
    }

    /** 订阅下按给定顺序挂着这些 Pipeline，并且全部命中这次事件。 */
    private List<PipelineModel> givenMatchingPipelines(Long... pipelineIds) {
        List<PipelineModel> pipelines = givenPipelines(pipelineIds);
        when(triggerMatcher.matches(any(), any(), any())).thenReturn(true);
        return pipelines;
    }

    /** 订阅下按给定顺序挂着这些 Pipeline；是否命中由 triggerMatcher 决定，默认不命中。 */
    private List<PipelineModel> givenPipelines(Long... pipelineIds) {
        List<GitHubTriggerConfigEntity> configs = new ArrayList<>();
        List<PipelineModel> pipelines = new ArrayList<>();
        for (Long pipelineId : pipelineIds) {
            configs.add(new GitHubTriggerConfigEntity().setPipelineId(pipelineId));
            pipelines.add(new PipelineModel().setId(pipelineId));
        }
        when(triggerConfigRepository.findAllBySubscriptionIdAndEnabledTrue(SUBSCRIPTION_ID))
            .thenReturn(configs);
        when(pipelineConfigDao.findAllById(any())).thenReturn(pipelines);
        return pipelines;
    }
}
