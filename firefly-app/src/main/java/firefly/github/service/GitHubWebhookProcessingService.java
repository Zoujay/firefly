package firefly.github.service;

import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.dao.GitHubWebhookDeliveryRepository;
import firefly.github.model.GitHubDeliveryPipelineStatus;
import firefly.github.model.GitHubDeliveryStatus;
import firefly.github.model.GitHubTriggerConfigEntity;
import firefly.github.model.GitHubWebhookDeliveryEntity;
import firefly.github.webhook.GitHubWebhookEvent;
import firefly.github.webhook.GitHubWebhookEventParser;
import firefly.model.pipeline.PipelineModel;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
public class GitHubWebhookProcessingService {

    private final GitHubWebhookDeliveryRepository deliveryRepository;
    private final GitHubTriggerConfigRepository triggerConfigRepository;
    private final IPipelineConfigDao pipelineConfigDao;
    private final GitHubWebhookEventParser eventParser;
    private final GitHubTriggerMatcher triggerMatcher;
    private final GitHubPipelineInvocationService invocationService;
    private final GitHubDeliveryStateService stateService;

    public GitHubWebhookProcessingService(
        GitHubWebhookDeliveryRepository deliveryRepository,
        GitHubTriggerConfigRepository triggerConfigRepository,
        IPipelineConfigDao pipelineConfigDao,
        GitHubWebhookEventParser eventParser,
        GitHubTriggerMatcher triggerMatcher,
        GitHubPipelineInvocationService invocationService,
        GitHubDeliveryStateService stateService) {
        this.deliveryRepository = deliveryRepository;
        this.triggerConfigRepository = triggerConfigRepository;
        this.pipelineConfigDao = pipelineConfigDao;
        this.eventParser = eventParser;
        this.triggerMatcher = triggerMatcher;
        this.invocationService = invocationService;
        this.stateService = stateService;
    }

    public void process(String deliveryId) {
        String processorId = UUID.randomUUID().toString();
        if (!stateService.claim(deliveryId, processorId)) {
            return;
        }
        try {
            GitHubWebhookDeliveryEntity delivery =
                deliveryRepository
                    .findByDeliveryId(deliveryId)
                    .orElseThrow(
                        () ->
                            new IllegalStateException(
                                "GitHub delivery was not found: "
                                    + deliveryId));
            GitHubWebhookEvent event =
                eventParser
                    .parse(
                        delivery.getDeliveryId(),
                        delivery.getEventType(),
                        delivery.getPayload().getBytes(StandardCharsets.UTF_8))
                    .withReceivedAt(delivery.getReceivedAt().toInstant(ZoneOffset.UTC));
            List<GitHubTriggerConfigEntity> configs =
                triggerConfigRepository.findAllBySubscriptionIdAndEnabledTrue(
                    delivery.getSubscriptionId());
            Set<Long> pipelineIds = new LinkedHashSet<>();
            configs.forEach(config -> pipelineIds.add(config.getPipelineId()));
            Map<Long, PipelineModel> pipelines = new HashMap<>();
            pipelineConfigDao
                .findAllById(pipelineIds)
                .forEach(pipeline -> pipelines.put(pipeline.getId(), pipeline));

            int matches = 0;
            List<String> errors = new ArrayList<>();
            List<RuntimeException> failures = new ArrayList<>();
            for (GitHubTriggerConfigEntity config : configs) {
                PipelineModel pipeline = pipelines.get(config.getPipelineId());
                if (pipeline == null || !triggerMatcher.matches(event, config, pipeline)) {
                    continue;
                }
                matches++;
                try {
                    invocationService.invoke(event, pipeline);
                } catch (RuntimeException exception) {
                    // 一条 Pipeline 触发失败不能挡住同一个仓库的其他 Pipeline：
                    // 记下这条的失败，继续触发其余的。
                    log.error(
                        "GitHub delivery {} failed to trigger pipeline {}",
                        deliveryId,
                        pipeline.getId(),
                        exception);
                    String error = describe(exception);
                    errors.add("pipeline " + pipeline.getId() + ": " + error);
                    failures.add(exception);
                    recordPipelineFailure(delivery, pipeline.getId(), error);
                }
            }
            if (!failures.isEmpty()) {
                // 只要有一条失败，整个 Delivery 就要重试；重试时已经成功的 Pipeline 会被跳过。
                IllegalStateException failure =
                    new IllegalStateException(
                        "Failed to trigger "
                            + failures.size()
                            + " of "
                            + matches
                            + " matched pipelines: "
                            + String.join("; ", errors),
                        failures.get(0));
                failures.stream().skip(1).forEach(failure::addSuppressed);
                throw failure;
            }
            stateService.finish(
                deliveryId,
                processorId,
                matches == 0 ? GitHubDeliveryStatus.IGNORED : GitHubDeliveryStatus.SUCCESS,
                "");
        } catch (Exception exception) {
            stateService.finish(
                deliveryId,
                processorId,
                GitHubDeliveryStatus.RETRYABLE,
                exception.getMessage());
            throw exception;
        }
    }

    private void recordPipelineFailure(
        GitHubWebhookDeliveryEntity delivery, Long pipelineId, String error) {
        GitHubDeliveryPipelineStatus status =
            stateService.isLastAttempt(delivery)
                ? GitHubDeliveryPipelineStatus.DEAD
                : GitHubDeliveryPipelineStatus.RETRYABLE;
        try {
            invocationService.recordFailure(delivery.getDeliveryId(), pipelineId, status, error);
        } catch (RuntimeException exception) {
            // 失败记录本身写不进去时只打日志：不能因此中断其余 Pipeline，
            // Delivery 仍然会被标记为失败并带上错误摘要。
            log.error(
                "Failed to record the trigger failure of pipeline {} for GitHub delivery {}",
                pipelineId,
                delivery.getDeliveryId(),
                exception);
        }
    }

    private static String describe(RuntimeException exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
            ? exception.getClass().getSimpleName()
            : message;
    }
}
