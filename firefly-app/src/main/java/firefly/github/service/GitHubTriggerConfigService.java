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
     * Explicitly re-enables the GitHub trigger of a Pipeline, for example after its repository was
     * subscribed again. Resubscribing never does this by itself, so an administrator decides which
     * Pipelines resume CI/CD. The subscription row is locked so the change cannot interleave with
     * a deletion that is disabling the same triggers.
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
