package firefly.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubWebhookDeliveryRepository;
import firefly.github.model.GitHubDeliveryStatus;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;
import firefly.github.model.GitHubWebhookDeliveryEntity;
import firefly.github.service.GitHubDeliveryWriteResult;
import firefly.github.service.GitHubWebhookDeliveryWriter;
import firefly.github.webhook.GitHubWebhookEvent;
import firefly.service.outbox.OutboxService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class GitHubWebhookDeliveryWriterTests {

    @Mock
    private GitHubWebhookDeliveryRepository deliveryRepository;
    @Mock
    private GitHubRepositorySubscriptionRepository subscriptionRepository;
    @Mock
    private OutboxService outboxService;

    private GitHubWebhookDeliveryWriter writer;

    @BeforeEach
    void setUp() {
        // 重新投递的测试不会插入新行，所以这里用 lenient，免得严格模式报“多余的 stub”
        lenient()
            .when(deliveryRepository.saveAndFlush(any(GitHubWebhookDeliveryEntity.class)))
            .thenAnswer(invocation -> invocation.getArgument(0));
        writer =
            new GitHubWebhookDeliveryWriter(
                deliveryRepository,
                subscriptionRepository,
                outboxService,
                Clock.fixed(Instant.parse("2026-08-16T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void mismatchedPingIsPersistedAsRejected() {
        GitHubRepositorySubscriptionEntity subscription = subscription(null);

        GitHubDeliveryWriteResult result = writer.persist(subscription, ping(99L), "{}", 100L);

        assertTrue(result.rejected());
        ArgumentCaptor<GitHubWebhookDeliveryEntity> saved =
            ArgumentCaptor.forClass(GitHubWebhookDeliveryEntity.class);
        verify(deliveryRepository).save(saved.capture());
        assertEquals(GitHubDeliveryStatus.REJECTED, saved.getValue().getStatus());
        verifyNoInteractions(outboxService);
    }

    @Test
    void unboundPingUsesConditionalDatabaseBinding() {
        GitHubRepositorySubscriptionEntity subscription = subscription(null);
        when(subscriptionRepository.bindWebhookIfUnbound(
            1L,
            99L,
            GitHubSubscriptionStatus.PROVISIONING,
            GitHubSubscriptionStatus.ACTIVE,
            java.time.LocalDateTime.of(2026, 8, 16, 0, 0)))
            .thenReturn(1);

        GitHubDeliveryWriteResult result = writer.persist(subscription, ping(99L), "{}", 99L);

        assertTrue(result.created());
        assertFalse(result.rejected());
        verify(subscriptionRepository)
            .bindWebhookIfUnbound(
                1L,
                99L,
                GitHubSubscriptionStatus.PROVISIONING,
                GitHubSubscriptionStatus.ACTIVE,
                java.time.LocalDateTime.of(2026, 8, 16, 0, 0));
        // ping 只改订阅和投递记录，不写 Outbox，也就不会触发流水线
        verifyNoInteractions(outboxService);
    }

    @Test
    void concurrentDifferentHookCannotOverwriteWinner() {
        GitHubRepositorySubscriptionEntity subscription = subscription(null);
        when(subscriptionRepository.bindWebhookIfUnbound(
            1L,
            99L,
            GitHubSubscriptionStatus.PROVISIONING,
            GitHubSubscriptionStatus.ACTIVE,
            java.time.LocalDateTime.of(2026, 8, 16, 0, 0)))
            .thenReturn(0);
        when(subscriptionRepository.findByIdForUpdate(1L))
            .thenReturn(
                Optional.of(subscription(100L).setStatus(GitHubSubscriptionStatus.ACTIVE)));

        GitHubDeliveryWriteResult result = writer.persist(subscription, ping(99L), "{}", 99L);

        assertTrue(result.rejected());
    }

    @Test
    void losingABindingRaceToTheSameHookIsASuccess() {
        // 同一个 Hook 的两个 ping 同时到达：条件更新没命中，加锁读到对方已经绑定了同一个 Hook，按成功处理
        GitHubRepositorySubscriptionEntity subscription = subscription(null);
        when(subscriptionRepository.bindWebhookIfUnbound(
            1L,
            99L,
            GitHubSubscriptionStatus.PROVISIONING,
            GitHubSubscriptionStatus.ACTIVE,
            java.time.LocalDateTime.of(2026, 8, 16, 0, 0)))
            .thenReturn(0);
        when(subscriptionRepository.findByIdForUpdate(1L))
            .thenReturn(
                Optional.of(subscription(99L).setStatus(GitHubSubscriptionStatus.ACTIVE)));

        GitHubDeliveryWriteResult result = writer.persist(subscription, ping(99L), "{}", 99L);

        assertTrue(result.created());
        assertFalse(result.rejected());
        verify(subscriptionRepository, never()).findById(any());
    }

    @Test
    void redeliveredRejectedPingIsCheckedAgainAndActivatesTheSubscription() {
        // 以前读错 Hook ID 时被拒绝的 ping，GitHub 重新投递时 Delivery ID 不变
        GitHubWebhookDeliveryEntity stored =
            storedPing(GitHubDeliveryStatus.REJECTED, "GitHub ping Hook ID does not match its header");
        when(deliveryRepository.findByDeliveryId("delivery")).thenReturn(Optional.of(stored));
        when(deliveryRepository.lockStatus(5L)).thenReturn("REJECTED");
        when(subscriptionRepository.bindWebhookIfUnbound(
            1L,
            99L,
            GitHubSubscriptionStatus.PROVISIONING,
            GitHubSubscriptionStatus.ACTIVE,
            java.time.LocalDateTime.of(2026, 8, 16, 0, 0)))
            .thenReturn(1);

        GitHubDeliveryWriteResult result =
            writer.persist(subscription(null), ping(99L), "{\"hook_id\":99}", 99L);

        assertTrue(result.created());
        assertFalse(result.rejected());
        verify(deliveryRepository, never()).saveAndFlush(any(GitHubWebhookDeliveryEntity.class));
        verify(deliveryRepository).save(stored);
        assertEquals(GitHubDeliveryStatus.SUCCESS, stored.getStatus());
        assertEquals("", stored.getLastError());
        assertEquals(java.time.LocalDateTime.of(2026, 8, 16, 0, 0), stored.getProcessingFinishedAt());
        verifyNoInteractions(outboxService);
    }

    @Test
    void redeliveredRejectedPingThatStillDoesNotMatchStaysRejected() {
        GitHubWebhookDeliveryEntity stored =
            storedPing(GitHubDeliveryStatus.REJECTED, "GitHub Hook ID is already bound");
        when(deliveryRepository.findByDeliveryId("delivery")).thenReturn(Optional.of(stored));
        when(deliveryRepository.lockStatus(5L)).thenReturn("REJECTED");

        GitHubDeliveryWriteResult result = writer.persist(subscription(null), ping(99L), "{}", 100L);

        assertTrue(result.rejected());
        verify(deliveryRepository).save(stored);
        assertEquals(GitHubDeliveryStatus.REJECTED, stored.getStatus());
        assertEquals("GitHub ping Hook ID does not match its header", stored.getLastError());
        verifyNoInteractions(subscriptionRepository, outboxService);
    }

    @Test
    void redeliveryThatLostTheRaceToAnotherRedeliveryIsADuplicate() {
        // 同一个 ping 的两次重新投递同时到达：加锁后读到对方已经把它改成了 SUCCESS，按重复处理，不再改写
        GitHubWebhookDeliveryEntity stored =
            storedPing(GitHubDeliveryStatus.REJECTED, "GitHub ping Hook ID does not match its header");
        when(deliveryRepository.findByDeliveryId("delivery")).thenReturn(Optional.of(stored));
        when(deliveryRepository.lockStatus(5L)).thenReturn("SUCCESS");

        GitHubDeliveryWriteResult result = writer.persist(subscription(null), ping(99L), "{}", 99L);

        assertFalse(result.created());
        assertFalse(result.rejected());
        verify(deliveryRepository, never()).save(any(GitHubWebhookDeliveryEntity.class));
        verifyNoInteractions(subscriptionRepository, outboxService);
    }

    @Test
    void rejectedPingOfAnotherSubscriptionIsNotTakenOver() {
        // Delivery ID 不在签名范围内：别的订阅签名的 ping 借用这个 ID，不能改写这条记录
        GitHubWebhookDeliveryEntity stored =
            storedPing(GitHubDeliveryStatus.REJECTED, "GitHub ping Hook ID does not match its header")
                .setSubscriptionId(77L);
        when(deliveryRepository.findByDeliveryId("delivery")).thenReturn(Optional.of(stored));

        GitHubDeliveryWriteResult result = writer.persist(subscription(null), ping(99L), "{}", 99L);

        assertFalse(result.created());
        assertFalse(result.rejected());
        verify(deliveryRepository, never()).lockStatus(any());
        verify(deliveryRepository, never()).save(any(GitHubWebhookDeliveryEntity.class));
        assertEquals(GitHubDeliveryStatus.REJECTED, stored.getStatus());
        assertEquals(77L, stored.getSubscriptionId());
        verifyNoInteractions(subscriptionRepository, outboxService);
    }

    @Test
    void successfulPingDeliveredAgainIsADuplicate() {
        when(deliveryRepository.findByDeliveryId("delivery"))
            .thenReturn(Optional.of(storedPing(GitHubDeliveryStatus.SUCCESS, "")));

        GitHubDeliveryWriteResult result = writer.persist(subscription(99L), ping(99L), "{}", 99L);

        assertFalse(result.created());
        assertFalse(result.rejected());
        verify(deliveryRepository, never()).save(any(GitHubWebhookDeliveryEntity.class));
        verifyNoInteractions(subscriptionRepository, outboxService);
    }

    @Test
    void pushDeliveredAgainIsADuplicateAndIsNotQueuedTwice() {
        when(deliveryRepository.findByDeliveryId("delivery"))
            .thenReturn(
                Optional.of(
                    storedPing(GitHubDeliveryStatus.SUCCESS, "").setEventType("push")));

        GitHubDeliveryWriteResult result = writer.persist(subscription(99L), push(), "{}", 99L);

        assertFalse(result.created());
        assertFalse(result.rejected());
        verify(deliveryRepository, never()).save(any(GitHubWebhookDeliveryEntity.class));
        verifyNoInteractions(outboxService);
    }

    private GitHubWebhookDeliveryEntity storedPing(GitHubDeliveryStatus status, String lastError) {
        return new GitHubWebhookDeliveryEntity()
            .setId(5L)
            .setDeliveryId("delivery")
            .setSubscriptionId(1L)
            .setEventType("ping")
            .setRepositoryId(2L)
            .setPayload("{}")
            .setStatus(status)
            .setProcessingAttempt(0)
            .setProcessorId("")
            .setLastError(lastError)
            .setReceivedAt(java.time.LocalDateTime.of(2026, 8, 15, 0, 0))
            .setProcessingFinishedAt(java.time.LocalDateTime.of(2026, 8, 15, 0, 0));
    }

    private GitHubWebhookEvent push() {
        return new GitHubWebhookEvent(
            "delivery",
            "push",
            null,
            2L,
            "acme/repo",
            "https://github.com/acme/repo",
            "https://github.com/acme/repo.git",
            null,
            "refs/heads/main",
            "main",
            null,
            "main",
            "abc123",
            3L,
            "octocat",
            Instant.parse("2026-08-16T00:00:00Z"),
            false,
            null);
    }

    private GitHubRepositorySubscriptionEntity subscription(Long webhookId) {
        return new GitHubRepositorySubscriptionEntity()
            .setId(1L)
            .setPublicId("subscription")
            .setGithubRepositoryId(2L)
            .setWebhookId(webhookId)
            .setStatus(GitHubSubscriptionStatus.PROVISIONING);
    }

    private GitHubWebhookEvent ping(Long hookId) {
        return new GitHubWebhookEvent(
            "delivery",
            "ping",
            null,
            2L,
            "acme/repo",
            "https://github.com/acme/repo",
            "https://github.com/acme/repo.git",
            hookId,
            null,
            null,
            null,
            null,
            null,
            3L,
            "octocat",
            Instant.parse("2026-08-16T00:00:00Z"),
            false,
            null);
    }
}
