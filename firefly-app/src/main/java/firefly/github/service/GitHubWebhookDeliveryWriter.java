package firefly.github.service;

import firefly.constant.KafkaConfiguration;
import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubWebhookDeliveryRepository;
import firefly.github.message.GitHubWebhookMessage;
import firefly.github.model.GitHubDeliveryStatus;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;
import firefly.github.model.GitHubWebhookDeliveryEntity;
import firefly.github.webhook.GitHubWebhookEvent;
import firefly.service.outbox.OutboxService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

@Service
@Slf4j
public class GitHubWebhookDeliveryWriter {

    private final GitHubWebhookDeliveryRepository deliveryRepository;
    private final GitHubRepositorySubscriptionRepository subscriptionRepository;
    private final OutboxService outboxService;
    private final Clock clock;

    public GitHubWebhookDeliveryWriter(
        GitHubWebhookDeliveryRepository deliveryRepository,
        GitHubRepositorySubscriptionRepository subscriptionRepository,
        OutboxService outboxService,
        Clock clock) {
        this.deliveryRepository = deliveryRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.outboxService = outboxService;
        this.clock = clock;
    }

    @Transactional
    public GitHubDeliveryWriteResult persist(
        GitHubRepositorySubscriptionEntity subscription,
        GitHubWebhookEvent event,
        String rawPayload,
        Long headerHookId) {
        GitHubWebhookDeliveryEntity stored =
            deliveryRepository.findByDeliveryId(event.deliveryId()).orElse(null);
        if (stored != null) {
            // GitHub 重新投递（Redeliver）时 X-GitHub-Delivery 不变。被拒绝过的 ping 重新校验一次绑定，
            // 否则被拒绝的 ping 再投递也只会得到“重复”：MANUAL 订阅在 Firefly 里没有别的办法再要一个 ping，
            // 订阅就永远激活不了。签名和仓库刚在入口重新校验过，ping 也不写 Outbox，重做一遍没有副作用。
            // 只认同一个订阅、同一个仓库的记录：Delivery ID 不在签名范围内，不能让别的订阅签名的请求
            // 借用这个 ID 改写它。其他事件、已经成功的 ping 照旧按重复处理
            if (event.ping()
                && isRejectedPing(stored)
                && Objects.equals(stored.getSubscriptionId(), subscription.getId())
                && Objects.equals(stored.getRepositoryId(), event.repositoryId())
                && stillRejected(stored)) {
                return finishPing(stored, subscription, event, headerHookId, now());
            }
            return GitHubDeliveryWriteResult.duplicate();
        }
        LocalDateTime now = now();
        GitHubWebhookDeliveryEntity delivery =
            deliveryRepository.saveAndFlush(
                new GitHubWebhookDeliveryEntity()
                    .setDeliveryId(event.deliveryId())
                    .setSubscriptionId(subscription.getId())
                    .setEventType(event.eventType())
                    .setAction(event.action())
                    .setRepositoryId(event.repositoryId())
                    .setPayload(rawPayload)
                    .setStatus(GitHubDeliveryStatus.RECEIVED)
                    .setProcessingAttempt(0)
                    .setProcessorId("")
                    .setLastError("")
                    .setReceivedAt(now));

        if (event.ping()) {
            return finishPing(delivery, subscription, event, headerHookId, now);
        }
        outboxService.enqueue(
            KafkaConfiguration.GITHUB_WEBHOOK_TOPIC,
            new GitHubWebhookMessage(event.deliveryId(), event.deliveryId()));
        return GitHubDeliveryWriteResult.accepted();
    }

    // 校验 ping 的绑定并记下结果：新收到的 ping，以及重新投递的、被拒绝过的 ping 都走这里
    private GitHubDeliveryWriteResult finishPing(
        GitHubWebhookDeliveryEntity delivery,
        GitHubRepositorySubscriptionEntity subscription,
        GitHubWebhookEvent event,
        Long headerHookId,
        LocalDateTime now) {
        String rejection = bindPing(subscription, event, headerHookId, now);
        if (rejection != null) {
            delivery.setStatus(GitHubDeliveryStatus.REJECTED)
                .setLastError(rejection)
                .setProcessingFinishedAt(now);
            deliveryRepository.save(delivery);
            log.warn(
                "Rejected GitHub ping delivery {} for subscription {}: {}",
                event.deliveryId(),
                subscription.getPublicId(),
                rejection);
            return GitHubDeliveryWriteResult.rejectedResult();
        }
        // 重新校验通过时，清掉上次被拒绝的原因
        delivery.setStatus(GitHubDeliveryStatus.SUCCESS)
            .setLastError("")
            .setProcessingFinishedAt(now);
        deliveryRepository.save(delivery);
        return GitHubDeliveryWriteResult.accepted();
    }

    private static boolean isRejectedPing(GitHubWebhookDeliveryEntity delivery) {
        return "ping".equals(delivery.getEventType())
            && delivery.getStatus() == GitHubDeliveryStatus.REJECTED;
    }

    // 锁住这条投递，确认它现在仍是 REJECTED：同一个 ping 的两次重新投递同时到达时，后到的那个在这里
    // 等前一个提交，看到已经是 SUCCESS 就按重复处理，不会再把前一个的结果改回 REJECTED
    private boolean stillRejected(GitHubWebhookDeliveryEntity stored) {
        return GitHubDeliveryStatus.REJECTED.name().equals(deliveryRepository.lockStatus(stored.getId()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean persistRejectedBindingConflict(
        GitHubRepositorySubscriptionEntity subscription,
        GitHubWebhookEvent event,
        String rawPayload) {
        if (deliveryRepository.findByDeliveryId(event.deliveryId()).isPresent()) {
            return false;
        }
        LocalDateTime now = now();
        deliveryRepository.saveAndFlush(
            new GitHubWebhookDeliveryEntity()
                .setDeliveryId(event.deliveryId())
                .setSubscriptionId(subscription.getId())
                .setEventType(event.eventType())
                .setAction(event.action())
                .setRepositoryId(event.repositoryId())
                .setPayload(rawPayload)
                .setStatus(GitHubDeliveryStatus.REJECTED)
                .setProcessingAttempt(0)
                .setProcessorId("")
                .setLastError("GitHub Hook ID is already bound")
                .setReceivedAt(now)
                .setProcessingFinishedAt(now));
        log.warn(
            "Rejected GitHub ping delivery {} because Hook ID binding conflicted",
            event.deliveryId());
        return true;
    }

    private String bindPing(
        GitHubRepositorySubscriptionEntity subscription,
        GitHubWebhookEvent event,
        Long headerHookId,
        LocalDateTime now) {
        if (event.hookId() == null || !event.hookId().equals(headerHookId)) {
            return "GitHub ping Hook ID does not match its header";
        }
        if (subscription.getWebhookId() == null) {
            int bound =
                subscriptionRepository.bindWebhookIfUnbound(
                    subscription.getId(),
                    headerHookId,
                    GitHubSubscriptionStatus.PROVISIONING,
                    GitHubSubscriptionStatus.ACTIVE,
                    now);
            if (bound == 1) {
                return null;
            }
            // 条件更新没有命中，说明并发的请求先改了这个订阅。用加锁读取拿最新提交的那一行：
            // MySQL 默认的可重复读隔离级别下，普通读取看到的是本事务开始时的快照（还没绑定），
            // 会把“已经绑定到同一个 Hook”误判成“绑定到了别的 Hook”
            GitHubRepositorySubscriptionEntity current =
                subscriptionRepository.findByIdForUpdate(subscription.getId()).orElse(null);
            return current != null
                && headerHookId.equals(current.getWebhookId())
                && current.getStatus() == GitHubSubscriptionStatus.ACTIVE
                ? null
                : "GitHub Hook ID was concurrently bound to a different webhook";
        } else if (!subscription.getWebhookId().equals(headerHookId)) {
            return "GitHub ping Hook ID does not match the subscription";
        }
        if (subscription.getStatus() == GitHubSubscriptionStatus.ACTIVE) {
            return null;
        }
        if (subscription.getStatus() != GitHubSubscriptionStatus.PROVISIONING) {
            return "GitHub subscription is not eligible for ping binding";
        }
        int activated =
            subscriptionRepository.activateBoundWebhook(
                subscription.getId(),
                headerHookId,
                GitHubSubscriptionStatus.PROVISIONING,
                GitHubSubscriptionStatus.ACTIVE,
                now);
        if (activated == 1) {
            return null;
        }
        // 同上：用加锁读取拿最新提交的那一行，不用本事务开始时的快照
        GitHubRepositorySubscriptionEntity current =
            subscriptionRepository.findByIdForUpdate(subscription.getId()).orElse(null);
        return current != null
            && headerHookId.equals(current.getWebhookId())
            && current.getStatus() == GitHubSubscriptionStatus.ACTIVE
            ? null
            : "GitHub subscription changed while ping binding was in progress";
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
