package firefly.github.service;

import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.message.GithubMessageEntity;
import firefly.constant.BuildStatus;
import firefly.constant.TriggerOrigin;
import firefly.github.dao.GitHubDeliveryPipelineRepository;
import firefly.github.model.GitHubDeliveryPipelineEntity;
import firefly.github.model.GitHubDeliveryPipelineStatus;
import firefly.github.webhook.GitHubWebhookEvent;
import firefly.model.pipeline.PipelineModel;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.trigger.TriggerCenter;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Service
public class GitHubPipelineInvocationService {

    private final GitHubDeliveryPipelineRepository deliveryPipelineRepository;
    private final IPipelineBuildService pipelineBuildService;
    private final TriggerCenter triggerCenter;
    private final Clock clock;

    public GitHubPipelineInvocationService(
        GitHubDeliveryPipelineRepository deliveryPipelineRepository,
        IPipelineBuildService pipelineBuildService,
        TriggerCenter triggerCenter,
        Clock clock) {
        this.deliveryPipelineRepository = deliveryPipelineRepository;
        this.pipelineBuildService = pipelineBuildService;
        this.triggerCenter = triggerCenter;
        this.clock = clock;
    }

    @Transactional
    public void invoke(GitHubWebhookEvent event, PipelineModel pipeline) {
        GitHubDeliveryPipelineEntity deliveryPipeline =
            deliveryPipelineRepository
                .findByDeliveryIdAndPipelineId(event.deliveryId(), pipeline.getId())
                .orElse(null);
        if (deliveryPipeline != null
            && deliveryPipeline.getStatus() == GitHubDeliveryPipelineStatus.SUCCESS) {
            return;
        }
        deliveryPipeline =
            nextAttempt(deliveryPipeline, event.deliveryId(), pipeline.getId())
                .setStatus(GitHubDeliveryPipelineStatus.PROCESSING)
                .setLastError("");
        deliveryPipelineRepository.saveAndFlush(deliveryPipeline);

        PipelineBuildDto build =
            new PipelineBuildDto()
                .setPipelineID(pipeline.getId())
                .setPipelineUUID(pipeline.getPipelineUUID())
                .setTriggerOrigin(TriggerOrigin.GITHUB)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.PENDING);
        Long pipelineBuildId = pipelineBuildService.buildPipeline(build);
        if (pipelineBuildId == null || pipelineBuildId <= 0) {
            throw new IllegalStateException("Failed to create GitHub pipeline build");
        }

        GithubMessageEntity message = new GithubMessageEntity();
        message.setDeliveryId(event.deliveryId())
            .setEventType(event.eventType())
            .setAction(event.action())
            .setRepositoryId(event.repositoryId())
            .setRepositoryFullName(event.repositoryFullName())
            .setRepositoryUrl(event.repositoryUrl())
            .setCloneUrl(event.cloneUrl())
            .setSourceBranch(event.sourceBranch())
            .setTargetBranch(event.targetBranch())
            .setMatchBranch(event.matchBranch())
            .setHeadSha(event.headSha())
            .setSenderId(event.senderId())
            .setSenderLogin(event.senderLogin())
            .setReceivedAt(event.receivedAt());
        message.setPipelineID(pipeline.getId())
            .setPipelineBuildID(pipelineBuildId)
            .setExecutionAttempt(0)
            .setTriggerOrigin(TriggerOrigin.GITHUB);
        triggerCenter.dispatch(message);

        deliveryPipeline
            .setPipelineBuildId(pipelineBuildId)
            .setStatus(GitHubDeliveryPipelineStatus.SUCCESS)
            .setUpdatedAt(now());
        deliveryPipelineRepository.save(deliveryPipeline);
    }

    /**
     * 记录某条 Pipeline 的触发失败，status 是 RETRYABLE 或 DEAD。
     *
     * <p>invoke 失败时它的事务已经整体回滚，包括 Delivery-Pipeline 记录本身，
     * 所以这里用新的事务单独保存失败状态、次数和错误摘要。
     */
    @Transactional
    public void recordFailure(
        String deliveryId, Long pipelineId, GitHubDeliveryPipelineStatus status, String error) {
        GitHubDeliveryPipelineEntity deliveryPipeline =
            deliveryPipelineRepository
                .findByDeliveryIdAndPipelineId(deliveryId, pipelineId)
                .orElse(null);
        if (deliveryPipeline != null
            && deliveryPipeline.getStatus() == GitHubDeliveryPipelineStatus.SUCCESS) {
            // 已经成功创建过 Build 的记录不能被改回失败，否则重试时会再创建一个 Build。
            return;
        }
        deliveryPipelineRepository.save(
            nextAttempt(deliveryPipeline, deliveryId, pipelineId)
                .setStatus(status)
                .setLastError(truncate(error)));
    }

    /** 返回这条 Delivery-Pipeline 记录并把处理次数加一；existing 为 null 时新建，次数从 1 开始。 */
    private GitHubDeliveryPipelineEntity nextAttempt(
        GitHubDeliveryPipelineEntity existing, String deliveryId, Long pipelineId) {
        LocalDateTime now = now();
        if (existing == null) {
            return new GitHubDeliveryPipelineEntity()
                .setDeliveryId(deliveryId)
                .setPipelineId(pipelineId)
                .setProcessingAttempt(1)
                .setCreatedAt(now)
                .setUpdatedAt(now);
        }
        return existing
            .setProcessingAttempt(existing.getProcessingAttempt() + 1)
            .setUpdatedAt(now);
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 2048 ? value : value.substring(0, 2048);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
