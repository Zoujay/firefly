package firefly.artifact.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import firefly.artifact.config.ArtifactClientConfiguration;
import firefly.artifact.config.ArtifactClientProperties;
import firefly.artifact.dto.ArtifactRepositoryInfo;
import firefly.artifact.dto.DownloadUrlResult;
import firefly.artifact.exception.ArtifactException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 用正式的装配方式（ArtifactClientConfiguration）创建客户端，经过真实的 HTTP 连接访问一个本机的
 * 假制品库服务：证明配置里的地址和超时确实生效，以及连接失败、超时、重定向都得到
 * ARTIFACT_SERVICE_UNAVAILABLE。
 */
class ArtifactServiceClientHttpTests {

    private static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    private static final String REPOSITORY_PATH = "/api/artifacts/repositories/" + REPOSITORY_ID;
    private static final String DOWNLOAD_PATH =
        "/internal/artifacts/repositories/"
            + REPOSITORY_ID
            + "/artifacts/order-service-1.8.2.jar/download-url";
    private static final String REPOSITORY_JSON =
        "{\"id\": \""
            + REPOSITORY_ID
            + "\", \"name\": \"demo\", \"type\": \"JAVA\", \"status\": \"ACTIVE\"}";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final CountDownLatch releaseSlowResponses = new CountDownLatch(1);
    private ExecutorService executor;
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        executor = Executors.newCachedThreadPool();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.start();
    }

    @AfterEach
    void stopServer() {
        releaseSlowResponses.countDown();
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void readsARepositoryOverHttp() {
        on(REPOSITORY_PATH, exchange -> respond(exchange, 200, REPOSITORY_JSON));

        ArtifactRepositoryInfo repository =
            client(Duration.ofSeconds(5)).getRepository(REPOSITORY_ID);

        assertEquals(REPOSITORY_ID, repository.id());
        assertTrue(repository.isActive());
        assertEquals(List.of("GET " + REPOSITORY_PATH), requests);
    }

    @Test
    void postsTheDownloadUrlRequestAsJson() throws Exception {
        List<String> bodies = new CopyOnWriteArrayList<>();
        List<String> contentTypes = new CopyOnWriteArrayList<>();
        on(
            DOWNLOAD_PATH,
            exchange -> {
                contentTypes.add(exchange.getRequestHeaders().getFirst("Content-Type"));
                bodies.add(
                    new String(
                        exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                respond(
                    exchange,
                    200,
                    "{\"url\": \"https://bucket.example.test/demo/order-service-1.8.2.jar\","
                        + " \"expiresAt\": \"2026-12-08T08:10:00Z\","
                        + " \"headers\": {\"If-Match\": \"\\\"etag\\\"\"}}");
            });

        DownloadUrlResult download =
            client(Duration.ofSeconds(5))
                .createDownloadUrl(
                    REPOSITORY_ID, "order-service-1.8.2.jar", "a".repeat(64), 48_211_736L);

        assertEquals("https://bucket.example.test/demo/order-service-1.8.2.jar", download.url());
        assertEquals(Instant.parse("2026-12-08T08:10:00Z"), download.expiresAt());
        assertEquals(Map.of("If-Match", "\"etag\""), download.headers());
        assertEquals(List.of("POST " + DOWNLOAD_PATH), requests);
        assertTrue(contentTypes.get(0).startsWith("application/json"), contentTypes.get(0));
        JsonNode body = objectMapper.readTree(bodies.get(0));
        assertEquals(2, body.size());
        assertEquals("a".repeat(64), body.get("sha256").asText());
        assertEquals(48_211_736L, body.get("sizeBytes").asLong());
    }

    @Test
    void passesAnErrorWithACodeThroughOverHttp() {
        on(
            DOWNLOAD_PATH,
            exchange -> {
                exchange.getRequestBody().readAllBytes();
                respond(
                    exchange,
                    409,
                    "{\"code\": \"ARTIFACT_OVERWRITTEN\", \"message\": \"uploaded again\"}");
            });

        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () ->
                    client(Duration.ofSeconds(5))
                        .createDownloadUrl(
                            REPOSITORY_ID, "order-service-1.8.2.jar", "a".repeat(64), 1L));

        assertEquals(409, exception.getStatus().value());
        assertEquals("ARTIFACT_OVERWRITTEN", exception.getCode());
        assertEquals("uploaded again", exception.getMessage());
    }

    @Test
    void aGatewayErrorWithoutACodeIsServiceUnavailable() {
        on(
            REPOSITORY_PATH,
            exchange -> respond(exchange, 502, "<html><body>Bad Gateway</body></html>"));

        assertUnavailable(client(Duration.ofSeconds(5)));

        // 不自动重试：只发出了一次请求。
        assertEquals(List.of("GET " + REPOSITORY_PATH), requests);
    }

    @Test
    void aRefusedConnectionIsServiceUnavailable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }

        ArtifactException exception =
            assertUnavailable(client("http://127.0.0.1:" + closedPort, Duration.ofSeconds(5)));

        assertInstanceOf(ResourceAccessException.class, exception.getCause());
    }

    /** 制品库服务接受了连接但迟迟不响应：到了配置的读取超时就放弃。 */
    @Test
    void aResponseSlowerThanTheReadTimeoutIsServiceUnavailable() {
        on(
            REPOSITORY_PATH,
            exchange -> {
                try {
                    releaseSlowResponses.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                respond(exchange, 200, REPOSITORY_JSON);
            });
        ArtifactServiceClient client = client(Duration.ofMillis(300));

        ArtifactException exception =
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> assertUnavailable(client));

        assertInstanceOf(ResourceAccessException.class, exception.getCause());
        assertEquals(List.of("GET " + REPOSITORY_PATH), requests);
    }

    /** 制品库服务是内部服务，不应该重定向；客户端不跟过去。 */
    @Test
    void aRedirectIsNotFollowed() {
        on(
            REPOSITORY_PATH,
            exchange -> {
                exchange.getResponseHeaders().set("Location", "/elsewhere");
                respond(exchange, 302, "");
            });
        on("/elsewhere", exchange -> respond(exchange, 200, REPOSITORY_JSON));

        assertUnavailable(client(Duration.ofSeconds(5)));

        assertEquals(List.of("GET " + REPOSITORY_PATH), requests);
    }

    private ArtifactServiceClient client(Duration readTimeout) {
        return client("http://127.0.0.1:" + server.getAddress().getPort(), readTimeout);
    }

    /** 与应用启动时相同的装配：超时和重定向设置来自 ArtifactClientConfiguration。 */
    private ArtifactServiceClient client(String baseUrl, Duration readTimeout) {
        ArtifactClientProperties properties = new ArtifactClientProperties();
        properties.getService().setBaseUrl(baseUrl);
        properties.getService().setConnectTimeout(Duration.ofSeconds(2));
        properties.getService().setReadTimeout(readTimeout);
        properties.validate();
        return new ArtifactClientConfiguration()
            .artifactServiceClient(properties, RestClient.builder(), objectMapper);
    }

    private ArtifactException assertUnavailable(ArtifactServiceClient client) {
        ArtifactException exception =
            assertThrows(ArtifactException.class, () -> client.getRepository(REPOSITORY_ID));
        assertEquals(503, exception.getStatus().value());
        assertEquals("ARTIFACT_SERVICE_UNAVAILABLE", exception.getCode());
        return exception;
    }

    /** 注册一个路径的处理逻辑；请求一到就记下来，不等它被响应。 */
    private void on(String path, HttpHandler handler) {
        server.createContext(
            path,
            exchange -> {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                handler.handle(exchange);
            });
    }

    private static void respond(HttpExchange exchange, int status, String body)
        throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(bytes);
        }
    }
}
