package firefly.volcano.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.volcengine.ApiClient;
import com.volcengine.ecs.EcsApi;

import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.config.VolcanoProperties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * 用一个本机的 HTTP 服务代替火山，检查 SDK 真实发出的请求，以及各种响应被归成哪一类。只有连接的
 * 地址和协议（http）与生产不同，其余设置都来自 {@link SdkVolcanoEcsClient#apiClient}。
 */
@ExtendWith(OutputCaptureExtension.class)
class SdkVolcanoEcsClientTests {

    private static final String ACCESS_KEY_ID = "AKLTtest0123456789";
    private static final String SECRET_ACCESS_KEY = "c2VjcmV0LXNlY3JldC1zZWNyZXQ=";
    private static final String INSTANCE_ID = "i-ycexample0000000000";
    private static final String COMMAND_CONTENT = "IyEvYmluL2Jhc2gK+/==";
    private static final String INVOCATION_NAME = "firefly-0123456789abcdef0123456789abcdef";

    private static final RunCommandSpec SPEC =
        new RunCommandSpec(
            INSTANCE_ID,
            INVOCATION_NAME,
            "Firefly deploy: pipelineBuild=1 jobBuild=2 attempt=0 app=order-service",
            COMMAND_CONTENT,
            "root",
            300);

    private final List<Map<String, String>> requests = new CopyOnWriteArrayList<>();
    private final List<Integer> clientPorts = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newCachedThreadPool();

    private HttpServer server;
    private volatile Function<Map<String, String>, Response> handler;

    private record Response(int status, String contentType, String body) {

        static Response json(int status, String body) {
            return new Response(status, "application/json", body);
        }
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        executor.shutdownNow();
        assertFalse(Thread.interrupted(), "a test left the interrupt flag set");
    }

    // ---- RunCommand ----

    @Test
    void sendsTheCommandOnce() {
        respond(200, result("{\"InvocationId\":\"ivk-1\",\"CommandId\":\"cmd-1\"}"));

        DispatchedCommand dispatched = client().runCommand(SPEC);

        assertEquals(new DispatchedCommand("ivk-1", "req-1"), dispatched);
        assertEquals(1, requests.size());
        Map<String, String> request = new TreeMap<>(requests.getFirst());
        assertEquals("RunCommand", request.remove("Action"));
        assertEquals("2020-04-01", request.remove("Version"));
        assertEquals(
            Map.of(
                "Type", "Shell",
                "ContentEncoding", "Base64",
                "CommandContent", COMMAND_CONTENT,
                "InstanceIds.1", INSTANCE_ID,
                "InvocationName", INVOCATION_NAME,
                "InvocationDescription", SPEC.invocationDescription(),
                "Username", "root",
                "Timeout", "300"),
            request);
    }

    /** 没有 InvocationId 就不知道命令有没有创建。 */
    @Test
    void treatsAMissingInvocationIdAsUnknown() {
        respond(200, result("{\"InvocationId\":\"\"}"));

        VolcanoApiException exception = runCommandFails();

        assertEquals(Kind.UNKNOWN, exception.getKind());
        assertEquals("req-1", exception.getRequestId());
        assertTrue(exception.getMessage().contains("response has no InvocationId"));
    }

    // ---- 错误的分类：只有火山明确拒绝才算没有执行 ----

    @ParameterizedTest
    @CsvSource({
        "400, InvalidParameter, REJECTED",
        "401, InvalidAccessKey, REJECTED",
        "403, AccessDenied, REJECTED",
        "404, InvalidInstanceId.NotFound, REJECTED",
        "409, OperationDenied.Conflict, REJECTED",
        "400, LimitExceeded.MaximumTimeout, REJECTED",
        "429, AccountFlowLimitExceeded, THROTTLED",
        "400, Throttling, THROTTLED",
        "503, RequestLimitExceeded, THROTTLED",
        "408, RequestExpired, UNKNOWN",
        "400, RequestTimeout, UNKNOWN",
        "400, RequestTimeoutException, UNKNOWN",
        "400, ResponseTimeout, UNKNOWN",
        "400, RequestError, UNKNOWN",
        "500, InternalError, UNKNOWN",
        "502, BadGateway, UNKNOWN",
        "503, ServiceUnavailable, UNKNOWN",
        "504, GatewayTimeout, UNKNOWN",
        "200, InvalidParameter, UNKNOWN"
    })
    void classifiesProviderErrors(int status, String code, Kind kind) {
        respond(status, error(code, "something is wrong"));

        VolcanoApiException exception = runCommandFails();

        assertEquals(kind, exception.getKind());
        assertEquals(status, exception.getHttpStatus());
        assertEquals(code, exception.getProviderCode());
        assertEquals("something is wrong", exception.getProviderMessage());
        assertEquals("req-1", exception.getRequestId());
        assertNull(exception.getCause());
        assertEquals(1, requests.size(), "the SDK must not retry");
    }

    /** 这些响应不是火山给出的，不能说明请求没有被执行。 */
    @ParameterizedTest
    @CsvSource({
        "400, application/json, ''",
        "400, application/json, '{}'",
        "403, text/html, '<html>Forbidden by the proxy</html>'",
        "404, text/plain, 'not found'",
        "413, text/html, '<html>Too Large</html>'",
        "502, text/html, '<html>Bad Gateway</html>'",
        "200, application/json, ''",
        "200, application/json, '[]'",
        "200, application/json, '{\"ResponseMetadata\":{\"RequestId\":\"req-1\"}}'",
        "200, application/json, '{\"ResponseMetadata\":{},\"Result\":null}'",
        "200, application/json, '{\"ResponseMetadata\":'",
        "200, text/html, '<html>Welcome</html>'"
    })
    void treatsResponsesWithoutAProviderCodeAsUnknown(int status, String type, String body) {
        handler = request -> new Response(status, type, body);

        VolcanoApiException exception = runCommandFails();

        assertEquals(Kind.UNKNOWN, exception.getKind(), exception.getMessage());
        assertEquals("", exception.getProviderCode());
        assertNull(exception.getCause());
        assertEquals(1, requests.size(), "the SDK must not retry");
    }

    @Test
    void doesNotFollowRedirects() {
        AtomicInteger redirected = new AtomicInteger();
        server.createContext(
            "/elsewhere",
            exchange -> {
                redirected.incrementAndGet();
                send(exchange, Response.json(200, result("{\"InvocationId\":\"ivk-2\"}")));
            });
        for (int status : new int[] {301, 302, 307, 308}) {
            requests.clear();
            handler = request -> Response.json(status, "");

            assertEquals(Kind.UNKNOWN, runCommandFails().getKind());

            assertEquals(1, requests.size());
        }
        assertEquals(0, redirected.get(), "the command must not be sent to another address");
    }

    @Test
    void treatsAReadTimeoutAsUnknown() {
        VolcanoProperties properties = properties(endpoint());
        properties.getEcs().setReadTimeout(Duration.ofMillis(300));
        handler =
            request -> {
                sleep(1500);
                return Response.json(200, result("{\"InvocationId\":\"ivk-1\"}"));
            };

        VolcanoApiException exception =
            assertThrows(
                VolcanoApiException.class, () -> client(properties).runCommand(SPEC));

        assertEquals(Kind.UNKNOWN, exception.getKind());
        assertEquals(0, exception.getHttpStatus());
        assertTrue(
            exception.getMessage().contains("java.net.SocketTimeoutException"),
            exception.getMessage());
        assertEquals(1, requests.size());
        assertFalse(Thread.currentThread().isInterrupted(), "a timeout is not an interruption");
    }

    @Test
    void treatsARefusedConnectionAsUnknown() throws IOException {
        String endpoint;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            endpoint = "127.0.0.1:" + socket.getLocalPort();
        }

        VolcanoApiException exception =
            assertThrows(
                VolcanoApiException.class, () -> client(properties(endpoint)).runCommand(SPEC));

        assertEquals(Kind.UNKNOWN, exception.getKind());
        assertTrue(
            exception.getMessage().contains("java.net.ConnectException"), exception.getMessage());
    }

    /** 收到请求之后断开连接：命令可能已经执行，OkHttp 自己也不能再发一次。 */
    @Test
    void doesNotResendAfterTheConnectionBreaks() throws Exception {
        AtomicInteger connections = new AtomicInteger();
        try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            executor.submit(
                () -> {
                    while (true) {
                        try (Socket connection = socket.accept()) {
                            connections.incrementAndGet();
                            connection.getInputStream().read(new byte[1024]);
                        }
                    }
                });
            SdkVolcanoEcsClient client =
                client(properties("127.0.0.1:" + socket.getLocalPort()));

            VolcanoApiException exception =
                assertThrows(VolcanoApiException.class, () -> client.runCommand(SPEC));

            assertEquals(Kind.UNKNOWN, exception.getKind());
            sleep(200);
            assertEquals(1, connections.get());
        }
    }

    /** 用到一条对方已经关闭的旧连接，看起来和"发出之后断线"一样，所以每次都用新的连接。 */
    @Test
    void opensANewConnectionForEveryCall() {
        respond(200, result("{\"InvocationId\":\"ivk-1\"}"));
        SdkVolcanoEcsClient client = client();

        client.runCommand(SPEC);
        sleep(100);
        client.runCommand(SPEC);

        assertEquals(2, clientPorts.size());
        assertNotEquals(clientPorts.get(0), clientPorts.get(1));
    }

    /**
     * 调用期间线程被中断：归为未知，并且中断标志仍然在，调用方才知道服务正在停止。两种线程都要测：
     * 消息由虚拟线程处理，人工重试的消息由 Web 容器的普通线程处理，它们被中断时的表现不同。
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void keepsTheInterruptFlag(boolean virtual) throws Exception {
        handler =
            request -> {
                sleep(1000);
                return Response.json(200, result("{\"InvocationId\":\"ivk-1\"}"));
            };
        SdkVolcanoEcsClient client = client();
        AtomicReference<VolcanoApiException> failure = new AtomicReference<>();
        AtomicInteger interrupted = new AtomicInteger();
        Thread thread =
            (virtual ? Thread.ofVirtual() : Thread.ofPlatform())
                .start(
                    () -> {
                        try {
                            Thread.currentThread().interrupt();
                            client.runCommand(SPEC);
                        } catch (VolcanoApiException exception) {
                            failure.set(exception);
                        }
                        interrupted.set(Thread.currentThread().isInterrupted() ? 1 : 0);
                    });
        thread.join();

        assertEquals(Kind.UNKNOWN, failure.get().getKind());
        assertEquals(1, interrupted.get());
    }

    // ---- 异常和日志里没有敏感信息 ----

    @Test
    void doesNotLeakTheCredentialsOrTheCommand(CapturedOutput output) {
        Logger sdkLogger = (Logger) LoggerFactory.getLogger("com.volcengine");
        Level previous = sdkLogger.getLevel();
        sdkLogger.setLevel(Level.DEBUG);
        try {
            respond(
                401,
                error(
                    "InvalidAccessKey",
                    "The access key " + ACCESS_KEY_ID + " and " + SECRET_ACCESS_KEY
                        + " is invalid, see https://example.com/help?token=abc"));

            VolcanoApiException exception = runCommandFails();

            assertEquals(
                "The access key <redacted> and <redacted> is invalid, see"
                    + " https://example.com/help?<redacted>",
                exception.getProviderMessage());
            String text = exception + exception.getMessage() + output.getAll();
            assertFalse(text.contains(ACCESS_KEY_ID), text);
            assertFalse(text.contains(SECRET_ACCESS_KEY), text);
            assertFalse(text.contains("IyEvYmluL2Jhc2gK"), text);
            assertFalse(text.contains("token=abc"), text);
        } finally {
            sdkLogger.setLevel(previous);
        }
        assertFalse(SPEC.toString().contains(COMMAND_CONTENT));
    }

    /** 没有错误码时，响应体的内容不进入异常：它可能是代理返回的任何东西。 */
    @Test
    void doesNotRepeatAnUnknownResponseBody() {
        handler = request -> new Response(502, "text/html", "<html>internal-host-7</html>");

        assertFalse(runCommandFails().getMessage().contains("internal-host-7"));
    }

    // ---- 查询云助手状态 ----

    @Test
    void readsTheCloudAssistantStatus() {
        respond(
            200,
            result(
                "{\"Instances\":[{\"InstanceId\":\"i-other\",\"Status\":\"Offline\"},"
                    + "{\"InstanceId\":\"" + INSTANCE_ID + "\",\"OSType\":\"Linux\","
                    + "\"Status\":\"Running\",\"ClientVersion\":\"1.2.3\","
                    + "\"LastHeartbeatTime\":\"2026-12-17T08:10:00Z\"}],\"TotalCount\":2}"));

        Optional<CloudAssistantStatus> status =
            client().describeCloudAssistantStatus(INSTANCE_ID);

        assertEquals(
            Optional.of(
                new CloudAssistantStatus(
                    INSTANCE_ID, "Linux", "Running", "1.2.3", "2026-12-17T08:10:00Z")),
            status);
        assertEquals("DescribeCloudAssistantStatus", requests.getFirst().get("Action"));
        assertEquals(INSTANCE_ID, requests.getFirst().get("InstanceIds.1"));
    }

    @Test
    void findsNoStatusForAnUnknownInstance() {
        for (String instances : List.of("[]", "null", "[{\"InstanceId\":\"i-other\"}]")) {
            respond(200, result("{\"Instances\":" + instances + "}"));

            assertTrue(client().describeCloudAssistantStatus(INSTANCE_ID).isEmpty(), instances);
        }
    }

    // ---- 按名称查找 ----

    /** 火山按名称模糊匹配，只有完全相同的才是要找的那一条。 */
    @Test
    void findsOnlyTheExactInvocationName() {
        respond(
            200,
            result(
                "{\"Invocations\":["
                    + invocation("ivk-1", INVOCATION_NAME + "0") + ","
                    + invocation("ivk-2", INVOCATION_NAME.substring(0, 20)) + ","
                    + invocation("ivk-3", INVOCATION_NAME) + "]}"));

        assertEquals(Optional.of("ivk-3"), client().findInvocationIdByName(INVOCATION_NAME));
        assertEquals(
            Optional.empty(), client().findInvocationIdByName(INVOCATION_NAME.toUpperCase()));
        assertEquals("DescribeInvocations", requests.getFirst().get("Action"));
        assertEquals(INVOCATION_NAME, requests.getFirst().get("InvocationName"));
    }

    @Test
    void findsNothingWhenThereAreNoInvocations() {
        for (String invocations : List.of("[]", "null")) {
            requests.clear();
            respond(200, result("{\"Invocations\":" + invocations + "}"));

            assertTrue(client().findInvocationIdByName(INVOCATION_NAME).isEmpty());
            assertEquals(1, requests.size());
        }
    }

    @Test
    void readsFurtherPages() {
        String fullPage =
            "[" + (invocation("ivk-x", "firefly-other") + ",").repeat(99)
                + invocation("ivk-x", "firefly-other") + "]";
        handler =
            request ->
                Response.json(
                    200,
                    result(
                        "{\"Invocations\":"
                            + ("3".equals(request.get("PageNumber"))
                                ? "[" + invocation("ivk-9", INVOCATION_NAME) + "]"
                                : fullPage)
                            + "}"));

        assertEquals(Optional.of("ivk-9"), client().findInvocationIdByName(INVOCATION_NAME));
        assertEquals(
            List.of("1", "2", "3"),
            requests.stream().map(request -> request.get("PageNumber")).toList());
        assertEquals("100", requests.getFirst().get("PageSize"));

        requests.clear();
        respond(200, result("{\"Invocations\":" + fullPage + "}"));
        assertTrue(client().findInvocationIdByName(INVOCATION_NAME).isEmpty());
        assertEquals(20, requests.size(), "the number of pages is limited");
    }

    // ---- 查询执行结果 ----

    @Test
    void readsTheInvocationResult() {
        respond(
            200,
            result(
                "{\"InvocationResults\":[{\"InstanceId\":\"i-other\"},{\"InstanceId\":\""
                    + INSTANCE_ID + "\",\"InvocationResultStatus\":\"Failed\",\"ExitCode\":3,"
                    + "\"ErrorCode\":\"ExitCodeNonzero\",\"ErrorMessage\":\"exit "
                    + ACCESS_KEY_ID + "\",\"Output\":\"aGk=\","
                    + "\"StartTime\":\"2026-12-17T08:10:00Z\","
                    + "\"EndTime\":\"2026-12-17T08:10:09Z\"}]}"));

        assertEquals(
            Optional.of(
                new InvocationResult(
                    "Failed",
                    3,
                    "ExitCodeNonzero",
                    "exit <redacted>",
                    "aGk=",
                    "2026-12-17T08:10:00Z",
                    "2026-12-17T08:10:09Z")),
            client().describeInvocationResult("ivk-1", INSTANCE_ID));
        assertEquals("DescribeInvocationResults", requests.getFirst().get("Action"));
        assertEquals("ivk-1", requests.getFirst().get("InvocationId"));
        assertEquals(INSTANCE_ID, requests.getFirst().get("InstanceId"));
    }

    @Test
    void fillsInMissingResultFields() {
        respond(
            200,
            result(
                "{\"InvocationResults\":[{\"InstanceId\":\"" + INSTANCE_ID
                    + "\",\"InvocationResultStatus\":\"Running\"}]}"));

        assertEquals(
            Optional.of(new InvocationResult("Running", null, "", "", "", "", "")),
            client().describeInvocationResult("ivk-1", INSTANCE_ID));
    }

    @Test
    void findsNoResultBeforeItExists() {
        for (String results : List.of("[]", "null", "[{\"InstanceId\":\"i-other\"}]")) {
            respond(200, result("{\"InvocationResults\":" + results + "}"));

            assertTrue(client().describeInvocationResult("ivk-1", INSTANCE_ID).isEmpty(), results);
        }
    }

    // ---- 其他 ----

    @Test
    void refusesToCallWithinATransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            SdkVolcanoEcsClient client = client();
            assertThrows(IllegalStateException.class, () -> client.runCommand(SPEC));
            assertThrows(
                IllegalStateException.class,
                () -> client.describeCloudAssistantStatus(INSTANCE_ID));
            assertThrows(
                IllegalStateException.class,
                () -> client.findInvocationIdByName(INVOCATION_NAME));
            assertThrows(
                IllegalStateException.class,
                () -> client.describeInvocationResult("ivk-1", INSTANCE_ID));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        assertEquals(0, requests.size());
    }

    @Test
    void usesHttpsAndTheConfiguredTimeouts() {
        VolcanoProperties properties = properties("");
        properties.getEcs().setConnectTimeout(Duration.ofSeconds(7));
        properties.getEcs().setReadTimeout(Duration.ofSeconds(9));

        ApiClient apiClient = SdkVolcanoEcsClient.apiClient(properties);

        assertEquals("ecs.cn-beijing.volcengineapi.com", apiClient.getEndpoint());
        assertEquals("cn-beijing", apiClient.getRegion());
        assertFalse(apiClient.getDisableSSL());
        assertTrue(apiClient.isVerifyingSsl());
        assertEquals(7000, apiClient.getConnectTimeout());
        assertEquals(9000, apiClient.getReadTimeout());
        assertFalse(apiClient.isAutoRetry());
        assertFalse(apiClient.getHttpClient().getRetryOnConnectionFailure());
    }

    // ---- 辅助方法 ----

    private VolcanoApiException runCommandFails() {
        return assertThrows(VolcanoApiException.class, () -> client().runCommand(SPEC));
    }

    private SdkVolcanoEcsClient client() {
        return client(properties(endpoint()));
    }

    private static SdkVolcanoEcsClient client(VolcanoProperties properties) {
        ApiClient apiClient = SdkVolcanoEcsClient.apiClient(properties);
        apiClient.setDisableSSL(true);
        return new SdkVolcanoEcsClient(new EcsApi(apiClient), properties);
    }

    private static VolcanoProperties properties(String endpoint) {
        VolcanoProperties properties = new VolcanoProperties();
        properties.setAccessKeyId(ACCESS_KEY_ID);
        properties.setSecretAccessKey(SECRET_ACCESS_KEY);
        properties.getEcs().setEndpoint(endpoint);
        return properties;
    }

    private String endpoint() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    private void respond(int status, String body) {
        handler = request -> Response.json(status, body);
    }

    private static String result(String result) {
        return "{\"ResponseMetadata\":{\"RequestId\":\"req-1\"},\"Result\":" + result + "}";
    }

    private static String error(String code, String message) {
        return "{\"ResponseMetadata\":{\"RequestId\":\"req-1\",\"Error\":{\"Code\":\""
            + code
            + "\",\"Message\":\""
            + message
            + "\"}}}";
    }

    private static String invocation(String id, String name) {
        return "{\"InvocationId\":\"" + id + "\",\"InvocationName\":\"" + name + "\"}";
    }

    private void handle(HttpExchange exchange) throws IOException {
        Map<String, String> request = parameters(exchange.getRequestURI().getRawQuery());
        requests.add(request);
        clientPorts.add(exchange.getRemoteAddress().getPort());
        send(exchange, handler.apply(request));
    }

    private void send(HttpExchange exchange, Response response) throws IOException {
        byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", response.contentType());
            if (response.status() / 100 == 3) {
                exchange.getResponseHeaders()
                    .set("Location", "http://" + endpoint() + "/elsewhere");
            }
            exchange.sendResponseHeaders(response.status(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                exchange.getResponseBody().write(body);
            }
        }
    }

    private static Map<String, String> parameters(String query) {
        Map<String, String> parameters = new TreeMap<>();
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            parameters.put(decode(parts[0]), parts.length < 2 ? "" : decode(parts[1]));
        }
        return parameters;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
