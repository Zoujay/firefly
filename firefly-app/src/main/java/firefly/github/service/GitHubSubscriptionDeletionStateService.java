package firefly.github.service;

import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.http.GitHubIntegrationException;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

@Service
public class GitHubSubscriptionDeletionStateService {

    private final GitHubRepositorySubscriptionRepository subscriptionRepository;
    private final GitHubTriggerConfigRepository triggerConfigRepository;
    private final Clock clock;

    public GitHubSubscriptionDeletionStateService(
        GitHubRepositorySubscriptionRepository subscriptionRepository,
        GitHubTriggerConfigRepository triggerConfigRepository,
        Clock clock) {
        this.subscriptionRepository = subscriptionRepository;
        this.triggerConfigRepository = triggerConfigRepository;
        this.clock = clock;
    }

    /**
     * 把订阅标记为 DELETING，并禁用绑定到它的所有 Pipeline 触发。订阅已经是 DELETED 时返回空：
     * 重复执行 DELETE 不能把它改回 DELETING，否则又要用到 GitHub 连接，还会阻止重新订阅。
     */
    @Transactional
    public Optional<GitHubSubscriptionDeletionTarget> begin(String subscriptionPublicId) {
        GitHubRepositorySubscriptionEntity subscription =
            subscriptionRepository
                .findByPublicId(subscriptionPublicId)
                .orElseThrow(() -> notFound(subscriptionPublicId));
        if (subscription.getStatus() == GitHubSubscriptionStatus.DELETED) {
            return Optional.empty();
        }
        LocalDateTime now = now();
        subscription
            .setStatus(GitHubSubscriptionStatus.DELETING)
            .setLastError("")
            .setUpdatedAt(now);
        subscriptionRepository.save(subscription);

        var configs = triggerConfigRepository.findAllBySubscriptionId(subscription.getId());
        configs.forEach(
            config ->
                config.setEnabled(false)
                    .setDisabledReason("SUBSCRIPTION_DELETED")
                    .setUpdatedAt(now));
        triggerConfigRepository.saveAll(configs);

        return Optional.of(
            new GitHubSubscriptionDeletionTarget(
                subscription.getId(),
                subscription.getPublicId(),
                subscription.getConnectionId(),
                subscription.getOwner(),
                subscription.getRepositoryName(),
                subscription.getWebhookId(),
                subscription.getRegistrationMode()));
    }

    /**
     * 保存一个 DELETED 或 ORPHANED 状态、已由调用方准备成新订阅的订阅。这一行保留原来的内部 ID，
     * Pipeline 的触发配置引用的正是这个 ID。锁住这一行并再次检查状态，可以防止两个并发请求
     * 都去重新创建它。
     *
     * <p>因删除而被禁用的触发配置会刻意保持禁用：按照设计，重新订阅后需要管理员显式启用它们。
     */
    @Transactional
    public GitHubRepositorySubscriptionEntity reopen(GitHubRepositorySubscriptionEntity prepared) {
        GitHubRepositorySubscriptionEntity current =
            subscriptionRepository
                .findByIdForUpdate(prepared.getId())
                .orElseThrow(() -> notFound(String.valueOf(prepared.getId())));
        if (!current.getStatus().isRetired()) {
            throw new GitHubIntegrationException(
                HttpStatus.CONFLICT,
                "GITHUB_SUBSCRIPTION_CONFLICT",
                "GitHub subscription changed while it was being recreated");
        }
        return subscriptionRepository.saveAndFlush(prepared);
    }

    @Transactional
    public void complete(Long subscriptionId) {
        update(subscriptionId, GitHubSubscriptionStatus.DELETED, "");
    }

    @Transactional
    public void fail(Long subscriptionId, GitHubSubscriptionStatus status, String error) {
        update(subscriptionId, status, truncate(error));
    }

    private void update(Long subscriptionId, GitHubSubscriptionStatus status, String error) {
        GitHubRepositorySubscriptionEntity subscription =
            subscriptionRepository
                .findById(subscriptionId)
                .orElseThrow(() -> notFound(String.valueOf(subscriptionId)));
        subscription.setStatus(status).setLastError(error).setUpdatedAt(now());
        subscriptionRepository.save(subscription);
    }

    private String truncate(String error) {
        if (error == null || error.isBlank()) {
            return "Remote GitHub webhook cleanup failed";
        }
        return error.length() <= 2048 ? error : error.substring(0, 2048);
    }

    private GitHubIntegrationException notFound(String id) {
        return new GitHubIntegrationException(
            HttpStatus.NOT_FOUND,
            "GITHUB_SUBSCRIPTION_NOT_FOUND",
            "GitHub repository subscription was not found: " + id);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
