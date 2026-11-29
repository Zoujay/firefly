package firefly.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.dto.GitHubTriggerConfigResponse;
import firefly.github.http.GitHubIntegrationException;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;
import firefly.github.model.GitHubTriggerConfigEntity;
import firefly.github.service.GitHubTriggerConfigService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class GitHubTriggerConfigServiceTests {

    private static final Clock CLOCK =
        Clock.fixed(Instant.parse("2026-08-16T00:00:00Z"), ZoneOffset.UTC);

    @Mock
    private GitHubTriggerConfigRepository triggerConfigRepository;
    @Mock
    private GitHubRepositorySubscriptionRepository subscriptionRepository;

    @Test
    void enablesTriggerDisabledByDeletionOnceSubscriptionIsActive() {
        GitHubTriggerConfigEntity config = disabledConfig();
        when(triggerConfigRepository.findByPipelineId(7L)).thenReturn(Optional.of(config));
        when(subscriptionRepository.findByIdForUpdate(1L))
            .thenReturn(Optional.of(subscription(GitHubSubscriptionStatus.ACTIVE)));

        GitHubTriggerConfigResponse response = service().enable(7L);

        assertTrue(config.getEnabled());
        assertEquals("", config.getDisabledReason());
        assertEquals(
            LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC), config.getUpdatedAt());
        verify(triggerConfigRepository).save(config);
        assertEquals(new GitHubTriggerConfigResponse(7L, "subscription", true, ""), response);
    }

    @Test
    void refusesToEnableTriggerWhileSubscriptionIsNotActive() {
        GitHubTriggerConfigEntity config = disabledConfig();
        when(triggerConfigRepository.findByPipelineId(7L)).thenReturn(Optional.of(config));
        when(subscriptionRepository.findByIdForUpdate(1L))
            .thenReturn(Optional.of(subscription(GitHubSubscriptionStatus.PROVISIONING)));

        GitHubIntegrationException exception =
            assertThrows(GitHubIntegrationException.class, () -> service().enable(7L));

        assertEquals("GITHUB_SUBSCRIPTION_NOT_ACTIVE", exception.getCode());
        assertFalse(config.getEnabled());
        verify(triggerConfigRepository, never()).save(any());
    }

    @Test
    void reportsPipelineWithoutGitHubTrigger() {
        when(triggerConfigRepository.findByPipelineId(7L)).thenReturn(Optional.empty());

        GitHubIntegrationException exception =
            assertThrows(GitHubIntegrationException.class, () -> service().enable(7L));

        assertEquals("GITHUB_TRIGGER_NOT_FOUND", exception.getCode());
        verifyNoInteractions(subscriptionRepository);
    }

    private GitHubTriggerConfigEntity disabledConfig() {
        return new GitHubTriggerConfigEntity()
            .setId(5L)
            .setPipelineId(7L)
            .setSubscriptionId(1L)
            .setEnabled(false)
            .setDisabledReason("SUBSCRIPTION_DELETED");
    }

    private GitHubRepositorySubscriptionEntity subscription(GitHubSubscriptionStatus status) {
        return new GitHubRepositorySubscriptionEntity()
            .setId(1L)
            .setPublicId("subscription")
            .setStatus(status);
    }

    private GitHubTriggerConfigService service() {
        return new GitHubTriggerConfigService(
            triggerConfigRepository, subscriptionRepository, CLOCK);
    }
}
