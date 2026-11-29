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
     * Marks a subscription DELETING and disables every Pipeline trigger bound to it. Returns empty
     * when the subscription is already DELETED: repeating DELETE must not move it back to
     * DELETING, which would need the GitHub connection again and block resubscribing.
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
     * Saves a DELETED or ORPHANED subscription that the caller has prepared as a new subscription.
     * The row keeps its internal ID, which Pipeline trigger configs reference. Locking the row and
     * checking its status again prevents two concurrent requests from both recreating it.
     *
     * <p>Trigger configs disabled by the deletion are deliberately left disabled: the design
     * requires an administrator to enable them explicitly after resubscribing.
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
