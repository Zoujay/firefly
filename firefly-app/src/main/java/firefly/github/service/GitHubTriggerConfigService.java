package firefly.github.service;

import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.dto.GitHubTriggerConfigResponse;
import firefly.github.http.GitHubIntegrationException;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;
import firefly.github.model.GitHubTriggerConfigEntity;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Service
public class GitHubTriggerConfigService {

    private final GitHubTriggerConfigRepository triggerConfigRepository;
    private final GitHubRepositorySubscriptionRepository subscriptionRepository;
    private final Clock clock;

    public GitHubTriggerConfigService(
        GitHubTriggerConfigRepository triggerConfigRepository,
        GitHubRepositorySubscriptionRepository subscriptionRepository,
        Clock clock) {
        this.triggerConfigRepository = triggerConfigRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.clock = clock;
    }

    /**
     * 显式重新启用某个 Pipeline 的 GitHub 触发，例如在它的仓库重新订阅之后。重新订阅本身
     * 从不做这件事，由管理员决定哪些 Pipeline 恢复 CI/CD。这里会锁住订阅行，避免这次修改与
     * 正在禁用同一批触发的删除操作交错执行。
     */
    @Transactional
    public GitHubTriggerConfigResponse enable(Long pipelineId) {
        GitHubTriggerConfigEntity config =
            triggerConfigRepository
                .findByPipelineId(pipelineId)
                .orElseThrow(
                    () ->
                        new GitHubIntegrationException(
                            HttpStatus.NOT_FOUND,
                            "GITHUB_TRIGGER_NOT_FOUND",
                            "GitHub trigger config was not found for the pipeline"));
        GitHubRepositorySubscriptionEntity subscription =
            subscriptionRepository
                .findByIdForUpdate(config.getSubscriptionId())
                .filter(item -> item.getStatus() == GitHubSubscriptionStatus.ACTIVE)
                .orElseThrow(
                    () ->
                        new GitHubIntegrationException(
                            HttpStatus.CONFLICT,
                            "GITHUB_SUBSCRIPTION_NOT_ACTIVE",
                            "The GitHub subscription of the pipeline must be ACTIVE"));
        if (!Boolean.TRUE.equals(config.getEnabled())) {
            config
                .setEnabled(true)
                .setDisabledReason("")
                .setUpdatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            triggerConfigRepository.save(config);
        }
        return new GitHubTriggerConfigResponse(
            pipelineId,
            subscription.getPublicId(),
            config.getEnabled(),
            config.getDisabledReason());
    }
}
