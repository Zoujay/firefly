package firefly.github.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import firefly.github.config.GitHubProperties;
import firefly.github.http.GitHubIntegrationException;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitHubApiClientTests {

    private static final String HOOK_URL = "https://api.github.com/repos/acme/repo/hooks/3";

    @Test
    void deletingWebhookThatNoLongerExistsSucceeds() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubApiClient client = new GitHubApiClient(new GitHubProperties(), builder);
        server.expect(requestTo(HOOK_URL))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withStatus(HttpStatus.NOT_FOUND));

        client.deleteWebhook("token", "acme", "repo", 3L);

        server.verify();
    }

    @Test
    void otherWebhookDeletionErrorsStillFail() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubApiClient client = new GitHubApiClient(new GitHubProperties(), builder);
        server.expect(requestTo(HOOK_URL))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withServerError());

        GitHubIntegrationException exception =
            assertThrows(
                GitHubIntegrationException.class,
                () -> client.deleteWebhook("token", "acme", "repo", 3L));

        assertEquals("GITHUB_UPSTREAM_ERROR", exception.getCode());
        server.verify();
    }
}
