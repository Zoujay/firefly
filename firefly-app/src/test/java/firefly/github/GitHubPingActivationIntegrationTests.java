package firefly.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.github.dao.GitHubRepositorySubscriptionRepository;
import firefly.github.dao.GitHubWebhookDeliveryRepository;
import firefly.github.model.GitHubDeliveryStatus;
import firefly.github.model.GitHubRegistrationMode;
import firefly.github.model.GitHubRepositorySubscriptionEntity;
import firefly.github.model.GitHubSubscriptionStatus;
import firefly.github.model.GitHubWebhookDeliveryEntity;
import firefly.github.security.EncryptedSecret;
import firefly.github.security.GitHubSecretCipher;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 通过真实的 Webhook 接口、签名校验、解析器和数据库证明：GitHub 发来的 ping 能让订阅变成 ACTIVE，
 * 以前被拒绝的 ping 重新投递后也能。
 *
 * <p>修复之前，解析器从 hook.hook_id 读 Hook ID，GitHub 的 ping 里没有这个字段（Hook ID 在顶层 hook_id），
 * 每个 ping 都被当成 Hook ID 对不上而拒绝，订阅永远停在 PROVISIONING；被拒绝的 ping 再投递也只会被当成重复。
 */
@FireflyIntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "firefly.github.storage.encryption-key=" + GitHubPingActivationIntegrationTests.KEY)
class GitHubPingActivationIntegrationTests {

    // 只给这个测试用的 AES-256 密钥：32 个 ASCII 字符 "firefly-github-ping-test-key-32b" 的 Base64
    static final String KEY = "ZmlyZWZseS1naXRodWItcGluZy10ZXN0LWtleS0zMmI=";

    private static final String SECRET = "ping-activation-test-secret";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GitHubRepositorySubscriptionRepository subscriptionRepository;

    @Autowired
    private GitHubWebhookDeliveryRepository deliveryRepository;

    @Autowired
    private GitHubSecretCipher secretCipher;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long repositoryId;
    private long hookId;

    @BeforeEach
    void setUp() {
        // 所有测试共用一个数据库：仓库 ID 和 Hook ID 都有唯一索引，每个测试各用一组随机值
        repositoryId = ThreadLocalRandom.current().nextLong(1_000_000_000L, Long.MAX_VALUE);
        hookId = ThreadLocalRandom.current().nextLong(1_000_000_000L, Long.MAX_VALUE);
    }

    @Test
    void manualSubscriptionBecomesActiveWhenGitHubPings() throws Exception {
        GitHubRepositorySubscriptionEntity subscription =
            subscription(GitHubRegistrationMode.MANUAL, null);
        String deliveryId = UUID.randomUUID().toString();

        deliver(deliveryId, SECRET)
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("ACCEPTED"));

        GitHubRepositorySubscriptionEntity saved = reload(subscription);
        assertEquals(GitHubSubscriptionStatus.ACTIVE, saved.getStatus());
        assertEquals(hookId, saved.getWebhookId());
        assertEquals(GitHubDeliveryStatus.SUCCESS, delivery(deliveryId).getStatus());
        assertEquals(0, outboxEvents(deliveryId));
    }

    @Test
    void autoSubscriptionBecomesActiveWhenGitHubPings() throws Exception {
        GitHubRepositorySubscriptionEntity subscription =
            subscription(GitHubRegistrationMode.AUTO, hookId);
        String deliveryId = UUID.randomUUID().toString();

        deliver(deliveryId, SECRET)
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("ACCEPTED"));

        assertEquals(GitHubSubscriptionStatus.ACTIVE, reload(subscription).getStatus());
        assertEquals(GitHubDeliveryStatus.SUCCESS, delivery(deliveryId).getStatus());
    }

    @Test
    void redeliveringAPingThatWasRejectedBeforeTheFixActivatesTheSubscription() throws Exception {
        GitHubRepositorySubscriptionEntity subscription =
            subscription(GitHubRegistrationMode.MANUAL, null);
        String deliveryId = UUID.randomUUID().toString();
        // 修复之前留下的记录：同一个 Delivery ID，状态 REJECTED
        LocalDateTime before = LocalDateTime.of(2026, 12, 1, 0, 0);
        deliveryRepository.saveAndFlush(
            new GitHubWebhookDeliveryEntity()
                .setDeliveryId(deliveryId)
                .setSubscriptionId(subscription.getId())
                .setEventType("ping")
                .setRepositoryId(repositoryId)
                .setPayload(ping())
                .setStatus(GitHubDeliveryStatus.REJECTED)
                .setProcessingAttempt(0)
                .setProcessorId("")
                .setLastError("GitHub ping Hook ID does not match its header")
                .setReceivedAt(before)
                .setProcessingFinishedAt(before));

        deliver(deliveryId, SECRET)
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("ACCEPTED"));

        GitHubWebhookDeliveryEntity delivery = delivery(deliveryId);
        assertEquals(GitHubDeliveryStatus.SUCCESS, delivery.getStatus());
        assertEquals("", delivery.getLastError());
        assertEquals(before, delivery.getReceivedAt());
        GitHubRepositorySubscriptionEntity saved = reload(subscription);
        assertEquals(GitHubSubscriptionStatus.ACTIVE, saved.getStatus());
        assertEquals(hookId, saved.getWebhookId());
        assertEquals(0, outboxEvents(deliveryId));
    }

    @Test
    void aPingDeliveredAgainAfterItSucceededIsADuplicate() throws Exception {
        subscription(GitHubRegistrationMode.MANUAL, null);
        String deliveryId = UUID.randomUUID().toString();
        deliver(deliveryId, SECRET).andExpect(jsonPath("$.status").value("ACCEPTED"));

        deliver(deliveryId, SECRET)
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("DUPLICATE"));

        assertEquals(GitHubDeliveryStatus.SUCCESS, delivery(deliveryId).getStatus());
    }

    @Test
    void aPingSignedWithTheWrongSecretIsRefusedAndNotStored() throws Exception {
        GitHubRepositorySubscriptionEntity subscription =
            subscription(GitHubRegistrationMode.MANUAL, null);
        String deliveryId = UUID.randomUUID().toString();

        deliver(deliveryId, "not-the-secret").andExpect(status().isForbidden());

        assertTrue(deliveryRepository.findByDeliveryId(deliveryId).isEmpty());
        GitHubRepositorySubscriptionEntity saved = reload(subscription);
        assertEquals(GitHubSubscriptionStatus.PROVISIONING, saved.getStatus());
        assertNull(saved.getWebhookId());
    }

    // 按 GitHub 的方式投递 ping：原始请求体、六个请求头，签名是用 secret 对请求体算的 HMAC-SHA256
    private ResultActions deliver(String deliveryId, String signingSecret) throws Exception {
        byte[] body = ping().getBytes(StandardCharsets.UTF_8);
        return mockMvc.perform(
            post("/api/github/webhooks")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "ping")
                .header("X-GitHub-Hook-ID", String.valueOf(hookId))
                .header("X-GitHub-Hook-Installation-Target-Type", "repository")
                .header("X-GitHub-Hook-Installation-Target-ID", String.valueOf(repositoryId))
                .header("X-Hub-Signature-256", "sha256=" + hmac(signingSecret, body))
                .content(body));
    }

    // GitHub ping 的形状：Hook ID 在顶层 hook_id，hook 对象里对应的是 id
    private String ping() {
        return """
            {
              "zen": "Design for failure.",
              "hook_id": %1$d,
              "hook": {
                "type": "Repository",
                "id": %1$d,
                "name": "web",
                "active": true,
                "events": ["push", "pull_request"],
                "config": {
                  "content_type": "json",
                  "insecure_ssl": "0",
                  "url": "https://firefly.example/api/github/webhooks"
                }
              },
              "repository": {
                "id": %2$d,
                "full_name": "acme/ping-%2$d",
                "html_url": "https://github.com/acme/ping-%2$d",
                "clone_url": "https://github.com/acme/ping-%2$d.git"
              },
              "sender": {"id": 7, "login": "octocat"}
            }
            """
            .formatted(hookId, repositoryId);
    }

    private GitHubRepositorySubscriptionEntity subscription(
        GitHubRegistrationMode mode, Long webhookId) {
        EncryptedSecret encrypted = secretCipher.encrypt(SECRET);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return subscriptionRepository.saveAndFlush(
            new GitHubRepositorySubscriptionEntity()
                .setPublicId(UUID.randomUUID().toString())
                .setGithubRepositoryId(repositoryId)
                .setNodeId("R_" + repositoryId)
                .setOwner("acme")
                .setRepositoryName("ping-" + repositoryId)
                .setFullName("acme/ping-" + repositoryId)
                .setHtmlUrl("https://github.com/acme/ping-" + repositoryId)
                .setCloneUrl("https://github.com/acme/ping-" + repositoryId + ".git")
                .setDefaultBranch("main")
                .setWebhookId(webhookId)
                .setRegistrationMode(mode)
                .setWebhookSecretCiphertext(encrypted.ciphertext())
                .setWebhookSecretNonce(encrypted.nonce())
                .setWebhookSecretKeyVersion(encrypted.keyVersion())
                .setEvents("[\"push\",\"pull_request\"]")
                .setStatus(GitHubSubscriptionStatus.PROVISIONING)
                .setLastError("")
                .setCreatedAt(now)
                .setUpdatedAt(now));
    }

    private GitHubRepositorySubscriptionEntity reload(GitHubRepositorySubscriptionEntity subscription) {
        return subscriptionRepository.findById(subscription.getId()).orElseThrow();
    }

    private GitHubWebhookDeliveryEntity delivery(String deliveryId) {
        return deliveryRepository.findByDeliveryId(deliveryId).orElseThrow();
    }

    // ping 不写 Outbox：push 和 PR 的 Outbox 消息以 Delivery ID 作 message_uuid，载荷里也带着它
    private int outboxEvents(String deliveryId) {
        Integer count =
            jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where message_uuid = ? or payload like ?",
                Integer.class,
                deliveryId,
                "%" + deliveryId + "%");
        return count == null ? 0 : count;
    }

    private static String hmac(String secret, byte[] body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }
}
