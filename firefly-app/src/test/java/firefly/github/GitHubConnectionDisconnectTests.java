package firefly.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.github.api.GitHubApiClient;
import firefly.github.dao.GitHubConnectionRepository;
import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubTriggerConfigRepository;
import firefly.github.model.GitHubConnectionEntity;
import firefly.github.model.GitHubConnectionStatus;
import firefly.github.model.GitHubRegistrationMode;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;
import firefly.github.model.GitHubTriggerConfigEntity;
import firefly.github.security.GitHubSecretCipher;
import firefly.github.service.GitHubConnectionDisconnectService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class GitHubConnectionDisconnectTests {

    private static final Clock CLOCK =
        Clock.fixed(Instant.parse("2026-08-16T00:00:00Z"), ZoneOffset.UTC);

    @Mock
    private GitHubConnectionRepository connectionRepository;
    @Mock
    private GitHubRepositorySubscriptionRepository subscriptionRepository;
    @Mock
    private GitHubTriggerConfigRepository triggerConfigRepository;
    @Mock
    private GitHubApiClient apiClient;
    @Mock
    private GitHubSecretCipher secretCipher;

    @Test
    void alreadyDeletedSubscriptionIsDetachedWithoutRemoteCleanup() {
        GitHubConnectionEntity connection = connection();
        GitHubRepositorySubscriptionEntity deleted =
            subscription(GitHubSubscriptionStatus.DELETED);
        when(connectionRepository.findByPublicId("connection")).thenReturn(Optional.of(connection));
        when(secretCipher.decrypt(null, null, null)).thenReturn("token");
        when(subscriptionRepository.findAllByConnectionId(2L)).thenReturn(List.of(deleted));

        service().disconnect("connection");

        assertEquals(GitHubSubscriptionStatus.DELETED, deleted.getStatus());
        assertNull(deleted.getConnectionId());
        verify(subscriptionRepository).save(deleted);
        verifyNoInteractions(apiClient, triggerConfigRepository);
        verify(connectionRepository).delete(connection);
    }

    @Test
    void activeSubscriptionIsDisabledRemovedAndDetached() {
        GitHubConnectionEntity connection = connection();
        GitHubRepositorySubscriptionEntity active = subscription(GitHubSubscriptionStatus.ACTIVE);
        GitHubTriggerConfigEntity config = new GitHubTriggerConfigEntity().setEnabled(true);
        when(connectionRepository.findByPublicId("connection")).thenReturn(Optional.of(connection));
        when(secretCipher.decrypt(null, null, null)).thenReturn("token");
        when(subscriptionRepository.findAllByConnectionId(2L)).thenReturn(List.of(active));
        when(triggerConfigRepository.findAllBySubscriptionId(1L)).thenReturn(List.of(config));

        service().disconnect("connection");

        verify(apiClient).deleteWebhook("token", "acme", "repo", 3L);
        assertEquals(GitHubSubscriptionStatus.DELETED, active.getStatus());
        assertNull(active.getConnectionId());
        assertFalse(config.getEnabled());
        assertEquals("CONNECTION_DISCONNECTED", config.getDisabledReason());
        verify(connectionRepository).delete(connection);
    }

    private GitHubConnectionEntity connection() {
        return new GitHubConnectionEntity()
            .setId(2L)
            .setPublicId("connection")
            .setStatus(GitHubConnectionStatus.ACTIVE);
    }

    private GitHubRepositorySubscriptionEntity subscription(GitHubSubscriptionStatus status) {
        return new GitHubRepositorySubscriptionEntity()
            .setId(1L)
            .setPublicId("subscription")
            .setConnectionId(2L)
            .setOwner("acme")
            .setRepositoryName("repo")
            .setRegistrationMode(GitHubRegistrationMode.AUTO)
            .setWebhookId(3L)
            .setStatus(status);
    }

    private GitHubConnectionDisconnectService service() {
        return new GitHubConnectionDisconnectService(
            connectionRepository,
            subscriptionRepository,
            triggerConfigRepository,
            apiClient,
            secretCipher,
            CLOCK);
    }
}
