package firefly.artifact.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.config.ArtifactClientProperties;
import firefly.artifact.dto.ArtifactRepositoryInfo;
import firefly.artifact.dto.DownloadUrlResult;
import firefly.artifact.dto.SelectableArtifact;
import firefly.artifact.dto.SelectableArtifactsPage;
import firefly.artifact.dto.SelectedArtifactInfo;
import firefly.artifact.exception.ArtifactException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.Map;

/**
 * ArtifactServiceClient 对请求和响应的处理。制品库服务由 MockRestServiceServer 模拟；经过真实
 * HTTP 连接的情况（连接被拒绝、读取超时、重定向）在 ArtifactServiceClientHttpTests 里。
 */
@ExtendWith(OutputCaptureExtension.class)
class ArtifactServiceClientTests {

    private static final String BASE_URL = "http://artifact-service.test";
    private static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    private static final String ARTIFACT_NAME = "order-service-1.8.2.jar";
    private static final String SHA256 =
        "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
    private static final long SIZE = 48_211_736L;

    private static final String REPOSITORY_URL =
        BASE_URL + "/api/artifacts/repositories/" + REPOSITORY_ID;
    private static final String INTERNAL_URL =
        BASE_URL + "/internal/artifacts/repositories/" + REPOSITORY_ID;
    private static final String SELECTED_URL =
        INTERNAL_URL + "/selectable-artifacts/" + ARTIFACT_NAME + "?limit=100";
    private static final String DOWNLOAD_URL =
        INTERNAL_URL + "/artifacts/" + ARTIFACT_NAME + "/download-url";

    /** 预签名地址里不能出现在日志和异常里的部分。 */
    private static final String PRESIGNED_HOST = "firefly-artifacts.tos-cn-beijing.volces.com";
    private static final String SIGNATURE = "0f1e2d3c4b5a69788796a5b4c3d2e1f0";
    private static final String PRESIGNED_URL =
        "https://"
            + PRESIGNED_HOST
            + "/demo/"
            + ARTIFACT_NAME
            + "?X-Tos-Expires=600&X-Tos-Signature="
            + SIGNATURE;

    private static final String REPOSITORY_JSON =
        """
        {
          "id": "%s",
          "name": "demo",
          "type": "JAVA",
          "description": "demo repository",
          "storageType": "TOS",
          "bucket": "firefly-artifacts",
          "status": "ACTIVE",
          "createdAt": "2026-12-08T08:00:00Z"
        }
        """
            .formatted(REPOSITORY_ID);

    private static final String SELECTED_JSON =
        """
        {
          "repository": {"id": "%s", "name": "demo", "type": "JAVA"},
          "artifactName": "%s",
          "uploadName": "order-service",
          "version": "1.8.2",
          "extension": "jar",
          "snapshot": false,
          "sizeBytes": %d,
          "sha256": "%s",
          "uploadedAt": "2026-12-08T08:00:00.123456Z",
          "addedLater": "fields this side does not know are ignored"
        }
        """
            .formatted(REPOSITORY_ID, ARTIFACT_NAME, SIZE, SHA256);

    private static final String DOWNLOAD_JSON =
        """
        {
          "url": "%s",
          "expiresAt": "2026-12-08T08:10:00Z",
          "headers": {"If-Match": "\\"9b2cf535f27731c974343645a3985328\\""}
        }
        """
            .formatted(PRESIGNED_URL);

    private MockRestServiceServer server;
    private ArtifactServiceClient client;

    @BeforeEach
    void setUp() {
        client = clientFor(BASE_URL);
    }

    @AfterEach
    void everyExpectedRequestWasSentExactlyOnce() {
        // 每个期望默认只允许出现一次：多发一次请求（比如自动重试）会在发送时就失败。
        server.verify();
    }

    @Test
    void readsARepository() {
        server
            .expect(requestTo(REPOSITORY_URL))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(REPOSITORY_JSON, MediaType.APPLICATION_JSON));

        ArtifactRepositoryInfo repository = client.getRepository(REPOSITORY_ID);

        assertEquals(REPOSITORY_ID, repository.id());
        assertEquals("demo", repository.name());
        assertEquals("JAVA", repository.type());
        assertEquals("ACTIVE", repository.status());
        assertTrue(repository.isActive());
    }

    /** 查询单个制品库不看状态，是不是 ACTIVE 由调用方判断。 */
    @Test
    void returnsARepositoryThatIsNotActive() {
        server
            .expect(requestTo(REPOSITORY_URL))
            .andRespond(
                withSuccess(
                    REPOSITORY_JSON.replace("\"ACTIVE\"", "\"DELETING\""),
                    MediaType.APPLICATION_JSON));

        assertFalse(client.getRepository(REPOSITORY_ID).isActive());
    }

    @Test
    void listsSelectableArtifactsWithinTheUploadNameOfThePipeline() {
        server
            .expect(
                requestTo(
                    INTERNAL_URL
                        + "/selectable-artifacts?limit=100&page=2&size=20"
                        + "&uploadName=order-service"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """
                    {
                      "repository": {"id": "%s", "name": "demo", "type": "JAVA"},
                      "limit": 100,
                      "items": [
                        {
                          "artifactName": "order-service-1.9.0-SNAPSHOT.jar",
                          "uploadName": "order-service",
                          "version": "1.9.0-SNAPSHOT",
                          "snapshot": true,
                          "sizeBytes": 2048,
                          "sha256": "%s",
                          "uploadedAt": "2026-12-08T09:00:00Z",
                          "uploadedBy": ""
                        }
                      ],
                      "page": 2,
                      "size": 20,
                      "total": 21
                    }
                    """
                        .formatted(REPOSITORY_ID, SHA256),
                    MediaType.APPLICATION_JSON));

        SelectableArtifactsPage page =
            client.listSelectableArtifacts(REPOSITORY_ID, "order-service", 100, 2, 20);

        assertEquals(REPOSITORY_ID, page.repository().id());
        assertEquals("demo", page.repository().name());
        assertEquals("JAVA", page.repository().type());
        assertEquals(100, page.limit());
        assertEquals(2, page.page());
        assertEquals(20, page.size());
        assertEquals(21, page.total());
        assertEquals(1, page.items().size());
        SelectableArtifact artifact = page.items().get(0);
        assertEquals("order-service-1.9.0-SNAPSHOT.jar", artifact.artifactName());
        assertEquals("order-service", artifact.uploadName());
        assertEquals("1.9.0-SNAPSHOT", artifact.version());
        assertTrue(artifact.snapshot());
        assertEquals(2048, artifact.sizeBytes());
        assertEquals(SHA256, artifact.sha256());
        assertEquals(Instant.parse("2026-12-08T09:00:00Z"), artifact.uploadedAt());
    }

    /** 没有限定上传名时不带 uploadName 参数，范围是整个制品库。 */
    @ParameterizedTest
    @ValueSource(strings = {"", "null"})
    void listsSelectableArtifactsOfTheWholeRepository(String uploadName) {
        server
            .expect(requestTo(INTERNAL_URL + "/selectable-artifacts?limit=7&page=1&size=50"))
            .andRespond(
                withSuccess(
                    """
                    {
                      "repository": {"id": "%s", "name": "demo", "type": "GOLANG"},
                      "limit": 7, "items": [], "page": 1, "size": 50, "total": 0
                    }
                    """
                        .formatted(REPOSITORY_ID),
                    MediaType.APPLICATION_JSON));

        SelectableArtifactsPage page =
            client.listSelectableArtifacts(
                REPOSITORY_ID, "null".equals(uploadName) ? null : uploadName, 7, 1, 50);

        assertTrue(page.items().isEmpty());
        assertEquals(0, page.total());
    }

    @Test
    void checksTheSelectedArtifactWithinTheUploadNameOfThePipeline() {
        server
            .expect(requestTo(SELECTED_URL + "&uploadName=order-service"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(SELECTED_JSON, MediaType.APPLICATION_JSON));

        SelectedArtifactInfo selected =
            client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, "order-service", 100);

        assertEquals(REPOSITORY_ID, selected.repository().id());
        assertEquals("demo", selected.repository().name());
        assertEquals(ARTIFACT_NAME, selected.artifactName());
        assertEquals("order-service", selected.uploadName());
        assertEquals("1.8.2", selected.version());
        assertEquals("jar", selected.extension());
        assertEquals(Boolean.FALSE, selected.snapshot());
        assertEquals(SIZE, selected.sizeBytes());
        assertEquals(SHA256, selected.sha256());
        assertEquals(Instant.parse("2026-12-08T08:00:00.123456Z"), selected.uploadedAt());
    }

    @Test
    void checksTheSelectedArtifactOfTheWholeRepository() {
        server
            .expect(requestTo(SELECTED_URL))
            .andRespond(withSuccess(SELECTED_JSON, MediaType.APPLICATION_JSON));

        client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, "", 100);
    }

    /** 没有扩展名的二进制：扩展名是空字符串，不算缺字段。 */
    @Test
    void acceptsASelectedArtifactWithoutAnExtension() {
        String binary =
            SELECTED_JSON
                .replace(ARTIFACT_NAME, "gateway-0.4.0")
                .replace("\"extension\": \"jar\"", "\"extension\": \"\"");
        server
            .expect(
                requestTo(INTERNAL_URL + "/selectable-artifacts/gateway-0.4.0?limit=100"))
            .andRespond(withSuccess(binary, MediaType.APPLICATION_JSON));

        SelectedArtifactInfo selected =
            client.getSelectableArtifact(REPOSITORY_ID, "gateway-0.4.0", null, 100);

        assertEquals("", selected.extension());
    }

    @Test
    void asksForTheDownloadUrlWithTheSnapshotChecksumAndSize() {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(
                content()
                    .json(
                        "{\"sha256\": \"" + SHA256 + "\", \"sizeBytes\": " + SIZE + "}",
                        JsonCompareMode.STRICT))
            .andRespond(withSuccess(DOWNLOAD_JSON, MediaType.APPLICATION_JSON));

        DownloadUrlResult download =
            client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE);

        assertEquals(PRESIGNED_URL, download.url());
        assertEquals(Instant.parse("2026-12-08T08:10:00Z"), download.expiresAt());
        assertEquals(
            Map.of("If-Match", "\"9b2cf535f27731c974343645a3985328\""), download.headers());
        assertThrows(
            UnsupportedOperationException.class, () -> download.headers().put("X-Other", "x"));
    }

    /** 地址里绑定了 VersionId 时没有需要带上的请求头。 */
    @ParameterizedTest
    @ValueSource(strings = {"\"headers\": {}", "\"headers\": null", "\"ignored\": 1"})
    void acceptsADownloadUrlWithoutHeaders(String headersField) {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andRespond(
                withSuccess(
                    """
                    {"url": "%s", "expiresAt": "2026-12-08T08:10:00Z", %s}
                    """
                        .formatted(PRESIGNED_URL, headersField),
                    MediaType.APPLICATION_JSON));

        DownloadUrlResult download =
            client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE);

        assertTrue(download.headers().isEmpty());
    }

    @Test
    void doesNotDoubleTheSlashWhenTheBaseUrlEndsWithOne() {
        client = clientFor(BASE_URL + "/");
        server
            .expect(requestTo(REPOSITORY_URL))
            .andRespond(withSuccess(REPOSITORY_JSON, MediaType.APPLICATION_JSON));

        client.getRepository(REPOSITORY_ID);
    }

    /** 带错误码的响应原样传递：状态码、错误码和消息都不变。 */
    @ParameterizedTest
    @CsvSource({
        "404, ARTIFACT_REPOSITORY_NOT_FOUND, Artifact repository was not found",
        "404, ARTIFACT_NOT_FOUND, Artifact was not found",
        "400, ARTIFACT_SELECTION_NOT_ALLOWED, Artifact does not belong to upload name",
        "400, ARTIFACT_SELECTION_OUT_OF_RANGE, Artifact is not among the most recent 100",
        "409, ARTIFACT_OVERWRITTEN, Artifact was uploaded again after it was selected",
        "409, ARTIFACT_OBJECT_MISSING, The stored object no longer exists",
        "409, ARTIFACT_OBJECT_CHANGED, The stored object no longer matches the index",
        "502, ARTIFACT_STORAGE_FAILED, Failed to prepare the download",
        "429, ARTIFACT_SOMETHING_ADDED_LATER, A code this side has never heard of"
    })
    void passesAnErrorWithACodeThrough(int status, String code, String message) {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andRespond(
                withStatus(HttpStatus.valueOf(status))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(errorBody(code, message)));

        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () -> client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE));

        assertEquals(status, exception.getStatus().value());
        assertEquals(code, exception.getCode());
        assertEquals(message, exception.getMessage());
    }

    @Test
    void passesAnErrorThroughOnEveryCall() {
        String notFound =
            errorBody("ARTIFACT_REPOSITORY_NOT_FOUND", "Artifact repository was not found");
        server
            .expect(requestTo(REPOSITORY_URL))
            .andRespond(
                withStatus(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(notFound));
        server
            .expect(requestTo(INTERNAL_URL + "/selectable-artifacts?limit=100&page=1&size=20"))
            .andRespond(
                withStatus(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(notFound));
        server
            .expect(requestTo(SELECTED_URL))
            .andRespond(
                withStatus(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(notFound));

        assertCode(
            404, "ARTIFACT_REPOSITORY_NOT_FOUND", () -> client.getRepository(REPOSITORY_ID));
        assertCode(
            404,
            "ARTIFACT_REPOSITORY_NOT_FOUND",
            () -> client.listSelectableArtifacts(REPOSITORY_ID, null, 100, 1, 20));
        assertCode(
            404,
            "ARTIFACT_REPOSITORY_NOT_FOUND",
            () -> client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, null, 100));
    }

    /** 错误码在、消息不在时，仍然原样传递错误码。 */
    @Test
    void passesAnErrorWithoutAMessageThrough() {
        server
            .expect(requestTo(SELECTED_URL))
            .andRespond(
                withStatus(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"code\": \"ARTIFACT_SELECTION_OUT_OF_RANGE\"}"));

        ArtifactException exception =
            assertCode(
                400,
                "ARTIFACT_SELECTION_OUT_OF_RANGE",
                () -> client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, null, 100));

        assertEquals(
            "Artifact service returned ARTIFACT_SELECTION_OUT_OF_RANGE", exception.getMessage());
    }

    /** 响应里没有制品库服务的错误码：不是它自己返回的，比如来自网关。 */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
            "502 | text/html | <html><body>Bad Gateway</body></html>",
            "503 | text/plain | upstream connect error",
            "500 | application/json | ''",
            "404 | application/json | {\"status\": 404, \"error\": \"Not Found\"}",
            "400 | application/json | {\"code\": 400, \"message\": \"numeric code\"}",
            "403 | application/json | {\"code\": \"FORBIDDEN\", \"message\": \"gateway\"}",
            "500 | application/json | {\"code\": null, \"message\": \"no code\"}",
            "500 | application/json | [\"ARTIFACT_NOT_FOUND\"]",
            "500 | application/json | {\"code\": \"ARTIFACT_"
        })
    void turnsAnErrorWithoutACodeIntoServiceUnavailable(int status, String type, String body) {
        server
            .expect(requestTo(REPOSITORY_URL))
            .andRespond(
                withStatus(HttpStatus.valueOf(status))
                    .contentType(MediaType.parseMediaType(type))
                    .body(body));

        ArtifactException exception = assertUnavailable(() -> client.getRepository(REPOSITORY_ID));

        assertEquals(
            "Artifact service is unavailable: failed to read the artifact repository",
            exception.getMessage());
    }

    @Test
    void turnsAConnectionFailureIntoServiceUnavailable() {
        server
            .expect(requestTo(SELECTED_URL))
            .andRespond(withException(new ConnectException("Connection refused")));

        ArtifactException exception =
            assertUnavailable(
                () -> client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, null, 100));

        assertInstanceOf(ResourceAccessException.class, exception.getCause());
    }

    @Test
    void turnsATimeoutIntoServiceUnavailable() {
        server
            .expect(requestTo(REPOSITORY_URL))
            .andRespond(withException(new SocketTimeoutException("Read timed out")));

        ArtifactException exception = assertUnavailable(() -> client.getRepository(REPOSITORY_ID));

        assertInstanceOf(ResourceAccessException.class, exception.getCause());
    }

    /** 状态码是 2xx，但内容不是这个接口该有的。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "<html><body>It works!</body></html>",
            "{\"id\": ",
            "null",
            "{}",
            "{\"id\": \"another-repository\", \"name\": \"demo\", \"type\": \"JAVA\","
                + " \"status\": \"ACTIVE\"}",
            "{\"id\": \"" + REPOSITORY_ID + "\", \"name\": \"demo\", \"type\": \"JAVA\"}",
            "{\"id\": \"" + REPOSITORY_ID + "\", \"name\": \"\", \"type\": \"JAVA\","
                + " \"status\": \"ACTIVE\"}"
        })
    void turnsAnUnusableRepositoryResponseIntoServiceUnavailable(String body) {
        server
            .expect(requestTo(REPOSITORY_URL))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertUnavailable(() -> client.getRepository(REPOSITORY_ID));
    }

    @Test
    void turnsAnEmptySuccessfulResponseIntoServiceUnavailable() {
        server.expect(requestTo(REPOSITORY_URL)).andRespond(withStatus(HttpStatus.NO_CONTENT));

        assertUnavailable(() -> client.getRepository(REPOSITORY_ID));
    }

    /** 所选制品的响应会被存成快照，字段不全或对不上时不能用。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "\"artifactName\": \"" + ARTIFACT_NAME + "\"|\"artifactName\": \"other-1.0.jar\"",
            "\"id\": \"" + REPOSITORY_ID + "\"|\"id\": \"another-repository\"",
            "\"name\": \"demo\"|\"name\": null",
            "\"uploadName\": \"order-service\"|\"uploadName\": \"\"",
            "\"version\": \"1.8.2\"|\"version\": null",
            "\"extension\": \"jar\"|\"extension\": null",
            "\"snapshot\": false|\"snapshot\": null",
            "\"sizeBytes\": " + SIZE + "|\"sizeBytes\": null",
            "\"sizeBytes\": " + SIZE + "|\"sizeBytes\": -1",
            "\"sha256\": \"" + SHA256 + "\"|\"sha256\": \"\"",
            "\"uploadedAt\": \"2026-12-08T08:00:00.123456Z\"|\"uploadedAt\": null"
        })
    void turnsAnIncompleteSelectedArtifactIntoServiceUnavailable(String replacement) {
        String[] parts = replacement.split("\\|");
        assertTrue(SELECTED_JSON.contains(parts[0]), parts[0]);
        server
            .expect(requestTo(SELECTED_URL))
            .andRespond(
                withSuccess(
                    SELECTED_JSON.replace(parts[0], parts[1]), MediaType.APPLICATION_JSON));

        assertUnavailable(
            () -> client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, null, 100));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "{\"repository\": null, \"items\": []}",
            "{\"repository\": {\"id\": \"another-repository\", \"name\": \"demo\","
                + " \"type\": \"JAVA\"}, \"items\": []}",
            "{\"repository\": {\"id\": \"" + REPOSITORY_ID + "\", \"name\": \"demo\","
                + " \"type\": \"JAVA\"}}"
        })
    void turnsAnIncompleteListIntoServiceUnavailable(String body) {
        server
            .expect(requestTo(INTERNAL_URL + "/selectable-artifacts?limit=100&page=1&size=20"))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertUnavailable(() -> client.listSelectableArtifacts(REPOSITORY_ID, null, 100, 1, 20));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "{\"expiresAt\": \"2026-12-08T08:10:00Z\", \"headers\": {}}",
            "{\"url\": \"\", \"expiresAt\": \"2026-12-08T08:10:00Z\", \"headers\": {}}",
            "{\"url\": \"" + PRESIGNED_URL + "\", \"headers\": {}}",
            "{\"url\": \""
                + PRESIGNED_URL
                + "\", \"expiresAt\": \"2026-12-08T08:10:00Z\", \"headers\": {\"If-Match\": null}}"
        })
    void turnsAnIncompleteDownloadUrlIntoServiceUnavailable(String body, CapturedOutput output) {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        ArtifactException exception =
            assertUnavailable(
                () -> client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE));

        assertNoPresignedUrl(exception, output);
    }

    /** 四个调用都不能在事务里发起：入口就报错，不发出请求。 */
    @Test
    void refusesToCallTheArtifactServiceInsideATransaction() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertInsideTransaction(() -> client.getRepository(REPOSITORY_ID));
            assertInsideTransaction(
                () -> client.listSelectableArtifacts(REPOSITORY_ID, null, 100, 1, 20));
            assertInsideTransaction(
                () -> client.getSelectableArtifact(REPOSITORY_ID, ARTIFACT_NAME, null, 100));
            assertInsideTransaction(
                () -> client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void refusesToCallTheArtifactServiceWhileAConnectionIsBound() {
        Object key = new Object();
        TransactionSynchronizationManager.bindResource(key, "a pooled connection");
        try {
            assertInsideTransaction(
                () -> client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE));
        } finally {
            TransactionSynchronizationManager.unbindResource(key);
        }
    }

    @Test
    void neverLogsTheDownloadUrlResponse(CapturedOutput output) {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andRespond(withSuccess(DOWNLOAD_JSON, MediaType.APPLICATION_JSON));

        DownloadUrlResult download =
            client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE);

        assertFalse(download.toString().contains(PRESIGNED_HOST), download.toString());
        assertFalse(download.toString().contains(SIGNATURE), download.toString());
        assertNoPresignedUrl(null, output);
    }

    /** 响应读不出来时，记录的是异常类型，不是可能带着地址的内容。 */
    @Test
    void neverLogsADownloadUrlResponseThatCannotBeRead(CapturedOutput output) {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andRespond(withSuccess(PRESIGNED_URL, MediaType.APPLICATION_JSON));

        ArtifactException exception =
            assertUnavailable(
                () -> client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE));

        assertTrue(output.getAll().contains("returned an unreadable response"), output.getAll());
        assertNoPresignedUrl(exception, output);
    }

    @Test
    void neverLogsTheBodyOfAnErrorWithoutACode(CapturedOutput output) {
        server
            .expect(requestTo(DOWNLOAD_URL))
            .andRespond(
                withStatus(HttpStatus.BAD_GATEWAY)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("upstream failed while proxying " + PRESIGNED_URL));

        ArtifactException exception =
            assertUnavailable(
                () -> client.createDownloadUrl(REPOSITORY_ID, ARTIFACT_NAME, SHA256, SIZE));

        assertTrue(output.getAll().contains("HTTP 502 without an error code"), output.getAll());
        assertNoPresignedUrl(exception, output);
    }

    private ArtifactServiceClient clientFor(String baseUrl) {
        ArtifactClientProperties properties = new ArtifactClientProperties();
        properties.getService().setBaseUrl(baseUrl);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        return new ArtifactServiceClient(properties, builder, new ObjectMapper());
    }

    private static String errorBody(String code, String message) {
        return """
            {"code": "%s", "message": "%s", "timestamp": "2026-12-08T08:00:00Z"}
            """
            .formatted(code, message);
    }

    private static ArtifactException assertCode(int status, String code, Executable call) {
        ArtifactException exception = assertThrows(ArtifactException.class, call);
        assertEquals(status, exception.getStatus().value());
        assertEquals(code, exception.getCode());
        return exception;
    }

    private static ArtifactException assertUnavailable(Executable call) {
        return assertCode(503, "ARTIFACT_SERVICE_UNAVAILABLE", call);
    }

    private static void assertInsideTransaction(Executable call) {
        IllegalStateException exception = assertThrows(IllegalStateException.class, call);
        assertEquals(
            "Calling the artifact service must run with no transaction or connection bound to"
                + " the thread",
            exception.getMessage());
    }

    /** 预签名地址不在日志里，也不在异常和它的原因链里。 */
    private static void assertNoPresignedUrl(Throwable exception, CapturedOutput output) {
        assertFalse(output.getAll().contains(PRESIGNED_HOST), output.getAll());
        assertFalse(output.getAll().contains(SIGNATURE), output.getAll());
        for (Throwable current = exception; current != null; current = current.getCause()) {
            assertFalse(current.toString().contains(PRESIGNED_HOST), current.toString());
            assertFalse(current.toString().contains(SIGNATURE), current.toString());
        }
        if (exception != null && !(exception.getCause() instanceof ResourceAccessException)) {
            assertNull(exception.getCause());
        }
    }
}
