package firefly.github.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

class GitHubWebhookEventParserTests {

    // GitHub 创建 Webhook 时发的 ping 的形状：Hook ID 在顶层 hook_id，hook 对象里对应的是 id，没有 hook.hook_id。
    // 按 GitHub 文档里 ping 事件和 Webhook 配置的结构整理，不是抓下来的真实投递
    private static final String GITHUB_PING =
        """
            {
              "zen": "Keep it logically awesome.",
              "hook_id": 123456789,
              "hook": {
                "type": "Repository",
                "id": 123456789,
                "name": "web",
                "active": true,
                "events": ["push", "pull_request"],
                "config": {
                  "content_type": "json",
                  "insecure_ssl": "0",
                  "url": "https://firefly.example/api/github/webhooks"
                },
                "updated_at": "2026-12-31T00:00:00Z",
                "created_at": "2026-12-31T00:00:00Z",
                "url": "https://api.github.com/repos/acme/repo/hooks/123456789",
                "ping_url": "https://api.github.com/repos/acme/repo/hooks/123456789/pings"
              },
              "repository": {
                "id": 42,
                "full_name": "acme/repo",
                "html_url": "https://github.com/acme/repo",
                "clone_url": "https://github.com/acme/repo.git"
              },
              "sender": {"id": 7, "login": "octocat"}
            }
            """;

    private final GitHubWebhookEventParser parser =
        new GitHubWebhookEventParser(new ObjectMapper());

    @Test
    void readsTheHookIdOfAGitHubPing() {
        GitHubWebhookEvent event =
            parser.parse(
                "44444444-4444-4444-4444-444444444444",
                "ping",
                GITHUB_PING.getBytes(StandardCharsets.UTF_8));

        assertTrue(event.ping());
        assertEquals(123456789L, event.hookId());
        assertEquals(42L, event.repositoryId());
    }

    @Test
    void fallsBackToTheIdOfTheHookObject() {
        GitHubWebhookEvent event =
            parser.parse(
                "55555555-5555-5555-5555-555555555555",
                "ping",
                """
                    {"hook":{"type":"Repository","id":987},"repository":{"id":42}}
                    """
                    .getBytes(StandardCharsets.UTF_8));

        assertEquals(987L, event.hookId());
    }

    @Test
    void normalizesPushHeadBranch() {
        GitHubWebhookEvent event =
            parser.parse(
                "11111111-1111-1111-1111-111111111111",
                "push",
                """
                    {
                      "ref":"refs/heads/release/1.0",
                      "after":"abc123",
                      "deleted":false,
                      "repository":{"id":42,"full_name":"acme/repo","html_url":"https://github.com/acme/repo","clone_url":"https://github.com/acme/repo.git"},
                      "sender":{"id":7,"login":"octocat"}
                    }
                    """
                    .getBytes(StandardCharsets.UTF_8));

        assertEquals("release/1.0", event.matchBranch());
        assertEquals("release/1.0", event.sourceBranch());
        assertEquals("abc123", event.headSha());
        assertEquals(42L, event.repositoryId());
    }

    @Test
    void ignoresTagPushForBranchMatchingAndUsesPullRequestBaseBranch() {
        GitHubWebhookEvent tag =
            parser.parse(
                "22222222-2222-2222-2222-222222222222",
                "push",
                """
                    {"ref":"refs/tags/v1","after":"abc","repository":{"id":42}}
                    """
                    .getBytes(StandardCharsets.UTF_8));
        assertNull(tag.matchBranch());

        GitHubWebhookEvent pullRequest =
            parser.parse(
                "33333333-3333-3333-3333-333333333333",
                "pull_request",
                """
                    {
                      "action":"synchronize",
                      "repository":{"id":42},
                      "pull_request":{"head":{"ref":"feature/a","sha":"def456"},"base":{"ref":"main"}}
                    }
                    """
                    .getBytes(StandardCharsets.UTF_8));
        assertEquals("feature/a", pullRequest.sourceBranch());
        assertEquals("main", pullRequest.targetBranch());
        assertEquals("main", pullRequest.matchBranch());
        assertEquals("def456", pullRequest.headSha());
    }
}
