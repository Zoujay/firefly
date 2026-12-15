package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.artifact.dto.DownloadUrlResult;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

class ArtifactDownloadTests {

    private static final String HOST = "firefly-artifacts.tos-cn-beijing.volces.com";
    private static final String SIGNATURE = "0f1e2d3c4b5a69788796a5b4c3d2e1f0";
    private static final String URL =
        "https://"
            + HOST
            + "/demo/order-service-1.8.2.jar?X-Tos-Credential=AKLTexample&X-Tos-Signature="
            + SIGNATURE;
    private static final Instant EXPIRES_AT = Instant.parse("2026-12-08T08:10:00Z");
    private static final String SHA256 = "a".repeat(64);

    /** toString() 不输出地址：这个对象被顺手打进日志时，预签名地址不会跟着出去。 */
    @Test
    void toStringDoesNotContainTheUrl() {
        ArtifactDownload download =
            new ArtifactDownload(
                URL,
                EXPIRES_AT,
                Map.of("If-Match", "\"etag\""),
                "order-service-1.8.2.jar",
                48_211_736L,
                SHA256);

        String text = download.toString();

        assertFalse(text.contains(HOST), text);
        assertFalse(text.contains(SIGNATURE), text);
        assertFalse(text.contains("AKLTexample"), text);
        assertFalse(text.contains("https://"), text);
        assertEquals(
            "ArtifactDownload[url=<redacted>, expiresAt=2026-12-08T08:10:00Z, headers=[If-Match],"
                + " artifactName=order-service-1.8.2.jar, sizeBytes=48211736, sha256="
                + SHA256
                + "]",
            text);
        // 字符串拼接和 String.valueOf 走的也是 toString()。
        assertFalse(("download: " + download).contains(HOST));
        assertFalse(String.valueOf(download).contains(SIGNATURE));
    }

    /** 请求头的值（例如 ETag）也不输出，只输出有哪些请求头。 */
    @Test
    void toStringDoesNotContainHeaderValues() {
        ArtifactDownload download =
            new ArtifactDownload(
                URL, EXPIRES_AT, Map.of("If-Match", "\"9b2cf535\""), "a-1.jar", 1L, SHA256);

        assertFalse(download.toString().contains("9b2cf535"), download.toString());
    }

    @Test
    void theUrlIsStillAvailableToTheDeployPlugin() {
        ArtifactDownload download =
            new ArtifactDownload(URL, EXPIRES_AT, Map.of(), "a-1.jar", 1L, SHA256);

        assertEquals(URL, download.url());
        assertEquals(EXPIRES_AT, download.expiresAt());
    }

    @Test
    void headersAreCopiedAndCannotBeChanged() {
        Map<String, String> headers = new HashMap<>(Map.of("If-Match", "\"etag\""));
        ArtifactDownload download =
            new ArtifactDownload(URL, EXPIRES_AT, headers, "a-1.jar", 1L, SHA256);
        headers.put("X-Added-Later", "x");

        assertEquals(Map.of("If-Match", "\"etag\""), download.headers());
        assertThrows(
            UnsupportedOperationException.class, () -> download.headers().put("X-Other", "x"));
        assertTrue(
            new ArtifactDownload(URL, EXPIRES_AT, null, "a-1.jar", 1L, SHA256)
                .headers()
                .isEmpty());
    }

    /** 制品库服务的响应对象同样不在 toString() 里输出地址。 */
    @Test
    void theClientResponseDoesNotPrintTheUrlEither() {
        String text =
            new DownloadUrlResult(URL, EXPIRES_AT, Map.of("If-Match", "\"etag\"")).toString();

        assertFalse(text.contains(HOST), text);
        assertFalse(text.contains(SIGNATURE), text);
        assertEquals(
            "DownloadUrlResult[url=<redacted>, expiresAt=2026-12-08T08:10:00Z,"
                + " headers=[If-Match]]",
            text);
        assertEquals(
            "DownloadUrlResult[url=<redacted>, expiresAt=2026-12-08T08:10:00Z, headers=[]]",
            new DownloadUrlResult(URL, EXPIRES_AT, null).toString());
    }
}
