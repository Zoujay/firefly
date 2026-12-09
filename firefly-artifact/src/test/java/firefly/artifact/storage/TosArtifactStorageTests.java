package firefly.artifact.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TosClientException;
import com.volcengine.tos.TosServerException;
import com.volcengine.tos.model.bucket.HeadBucketV2Input;
import com.volcengine.tos.model.bucket.HeadBucketV2Output;
import com.volcengine.tos.model.object.HeadObjectV2Input;
import com.volcengine.tos.model.object.HeadObjectV2Output;
import com.volcengine.tos.model.object.PutObjectInput;
import com.volcengine.tos.model.object.PutObjectOutput;

import firefly.artifact.config.ArtifactProperties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * TosArtifactStorage 怎样调用 TOS SDK、怎样解释它的返回。
 *
 * <p>除了预签名（本地计算，用的是真的 SDK 客户端），这里的 TOS 都是 Mockito 的替身，所以这些测试
 * 说明的是"按 SDK 的行为，代码会这样处理"，不能代替在真实 TOS 上做的合同测试。
 */
@ExtendWith(MockitoExtension.class)
class TosArtifactStorageTests {

    private static final String REGION = "cn-beijing";
    private static final String BUCKET = "firefly-artifacts";
    private static final String KEY = "order-artifacts/order-service-1.8.2.jar";
    private static final String ACCESS_KEY = "AKLTtest-access-key-0123456789";
    private static final String SECRET_KEY = "test-secret-key-must-never-be-printed==";

    @Mock
    private TOSV2 client;

    // ---- HeadBucket ----

    @Test
    void bucketInTheConfiguredRegionIsUsable() {
        when(client.headBucket(any(HeadBucketV2Input.class)))
            .thenReturn(new HeadBucketV2Output(null, REGION, null));

        assertEquals(BucketCheckResult.OK, storage().checkBucket(BUCKET));

        ArgumentCaptor<HeadBucketV2Input> input = ArgumentCaptor.forClass(HeadBucketV2Input.class);
        verify(client).headBucket(input.capture());
        assertEquals(BUCKET, input.getValue().getBucket());
    }

    @Test
    void bucketInAnotherRegionIsAMismatch() {
        when(client.headBucket(any(HeadBucketV2Input.class)))
            .thenReturn(new HeadBucketV2Output(null, "cn-shanghai", null));

        assertEquals(BucketCheckResult.REGION_MISMATCH, storage().checkBucket(BUCKET));
    }

    /** TOS 没有报告 Bucket 所在的 Region 时，不认为它不一致。 */
    @Test
    void bucketWithoutAReportedRegionIsUsable() {
        when(client.headBucket(any(HeadBucketV2Input.class))).thenReturn(new HeadBucketV2Output());

        assertEquals(BucketCheckResult.OK, storage().checkBucket(BUCKET));
    }

    @Test
    void missingBucketIsNotFound() {
        when(client.headBucket(any(HeadBucketV2Input.class)))
            .thenThrow(new TosServerException(404, "NoSuchBucket", "missing", "req-1", "host"));

        assertEquals(BucketCheckResult.NOT_FOUND, storage().checkBucket(BUCKET));
    }

    @Test
    void errorResponseNamingAnotherRegionIsAMismatch() {
        TosServerException exception =
            new TosServerException(301, "PermanentRedirect", "moved", "req-1", "host")
                .setHeader("X-Tos-Bucket-Region", "cn-shanghai");
        when(client.headBucket(any(HeadBucketV2Input.class))).thenThrow(exception);

        assertEquals(BucketCheckResult.REGION_MISMATCH, storage().checkBucket(BUCKET));
    }

    @Test
    void accessDeniedBucketCheckFails() {
        TosServerException denied =
            new TosServerException(403, "AccessDenied", "Access Denied", "req-403", "host");
        when(client.headBucket(any(HeadBucketV2Input.class))).thenThrow(denied);

        ArtifactStorageException exception =
            assertThrows(ArtifactStorageException.class, () -> storage().checkBucket(BUCKET));

        assertEquals(
            "TOS HeadBucket failed: status=403, code=AccessDenied, requestId=req-403",
            exception.getMessage());
        assertSame(denied, exception.getCause());
    }

    @Test
    void unreachableTosFailsTheBucketCheck() {
        when(client.headBucket(any(HeadBucketV2Input.class)))
            .thenThrow(new TosClientException("connect timed out", new IOException("timeout")));

        ArtifactStorageException exception =
            assertThrows(ArtifactStorageException.class, () -> storage().checkBucket(BUCKET));

        assertEquals("TOS HeadBucket failed: no usable response from TOS", exception.getMessage());
    }

    // ---- PutObject ----

    @Test
    void putObjectStreamsTheContentToTheGivenKey() {
        InputStream content = new ByteArrayInputStream(new byte[] {1, 2, 3});
        when(client.putObject(any(PutObjectInput.class)))
            .thenReturn(new PutObjectOutput().setEtag("\"etag-1\"").setVersionID("version-1"));

        StoredObject stored = storage().putObject(BUCKET, KEY, content, 3);

        assertEquals(new StoredObject("\"etag-1\"", "version-1"), stored);
        ArgumentCaptor<PutObjectInput> input = ArgumentCaptor.forClass(PutObjectInput.class);
        verify(client).putObject(input.capture());
        assertEquals(BUCKET, input.getValue().getBucket());
        assertEquals(KEY, input.getValue().getKey());
        assertSame(content, input.getValue().getContent());
        assertEquals(3, input.getValue().getContentLength());
    }

    /** Bucket 没有开启版本控制时，TOS 不返回 VersionId。 */
    @Test
    void putObjectWithoutVersioningHasNoVersionId() {
        when(client.putObject(any(PutObjectInput.class)))
            .thenReturn(new PutObjectOutput().setEtag("\"etag-1\""));

        StoredObject stored =
            storage().putObject(BUCKET, KEY, new ByteArrayInputStream(new byte[1]), 1);

        assertEquals("", stored.versionId());
    }

    @Test
    void putObjectWithoutAnEtagFails() {
        when(client.putObject(any(PutObjectInput.class))).thenReturn(new PutObjectOutput());

        ArtifactStorageException exception =
            assertThrows(
                ArtifactStorageException.class,
                () -> storage().putObject(BUCKET, KEY, new ByteArrayInputStream(new byte[1]), 1));

        assertEquals("TOS PutObject returned no ETag", exception.getMessage());
    }

    /** 错误消息里只留状态码、错误码和 RequestId，而且只留安全的字符；TOS 的原话不带出来。 */
    @Test
    void putObjectFailureCarriesOnlySanitisedProviderValues() {
        TosServerException failure =
            new TosServerException(
                    500,
                    "Internal Error\r\n<script>",
                    "secret detail from the provider " + SECRET_KEY,
                    "req-" + "9".repeat(200),
                    "host")
                .setEc("0017-00000003");
        when(client.putObject(any(PutObjectInput.class))).thenThrow(failure);

        ArtifactStorageException exception =
            assertThrows(
                ArtifactStorageException.class,
                () -> storage().putObject(BUCKET, KEY, new ByteArrayInputStream(new byte[1]), 1));

        String message = exception.getMessage();
        assertTrue(
            message.startsWith("TOS PutObject failed: status=500, code=InternalErrorscript"));
        assertTrue(message.contains(", ec=0017-00000003"));
        assertTrue(message.contains(", requestId=req-" + "9".repeat(124)));
        assertFalse(message.contains("9".repeat(125)));
        assertFalse(message.contains("secret detail"));
        assertFalse(message.contains(SECRET_KEY));
        assertFalse(message.contains("\n"));
        assertFalse(message.contains("<"));
        assertSame(failure, exception.getCause());
    }

    @Test
    void putObjectClientFailureIsAStorageFailure() {
        TosClientException failure =
            new TosClientException("request body ended", new IOException("broken pipe"));
        when(client.putObject(any(PutObjectInput.class))).thenThrow(failure);

        ArtifactStorageException exception =
            assertThrows(
                ArtifactStorageException.class,
                () -> storage().putObject(BUCKET, KEY, new ByteArrayInputStream(new byte[1]), 1));

        assertEquals("TOS PutObject failed: no usable response from TOS", exception.getMessage());
        assertSame(failure, exception.getCause());
    }

    // ---- HeadObject ----

    @Test
    void headObjectReturnsSizeEtagAndVersion() {
        HeadObjectV2Output output = mock(HeadObjectV2Output.class);
        when(output.getContentLength()).thenReturn(48_211_736L);
        when(output.getEtag()).thenReturn("\"etag-1\"");
        when(output.getVersionID()).thenReturn("version-1");
        when(client.headObject(any(HeadObjectV2Input.class))).thenReturn(output);

        Optional<ObjectMetadata> metadata = storage().headObject(BUCKET, KEY, "version-1");

        assertEquals(
            Optional.of(new ObjectMetadata(48_211_736L, "\"etag-1\"", "version-1")), metadata);
        ArgumentCaptor<HeadObjectV2Input> input = ArgumentCaptor.forClass(HeadObjectV2Input.class);
        verify(client).headObject(input.capture());
        assertEquals(BUCKET, input.getValue().getBucket());
        assertEquals(KEY, input.getValue().getKey());
        assertEquals("version-1", input.getValue().getVersionID());
    }

    @Test
    void headObjectWithoutAVersionAsksForTheCurrentObject() {
        HeadObjectV2Output output = mock(HeadObjectV2Output.class);
        when(output.getContentLength()).thenReturn(7L);
        when(output.getEtag()).thenReturn("\"etag-1\"");
        when(client.headObject(any(HeadObjectV2Input.class))).thenReturn(output);

        Optional<ObjectMetadata> metadata = storage().headObject(BUCKET, KEY, "");

        assertEquals(Optional.of(new ObjectMetadata(7L, "\"etag-1\"", "")), metadata);
        ArgumentCaptor<HeadObjectV2Input> input = ArgumentCaptor.forClass(HeadObjectV2Input.class);
        verify(client).headObject(input.capture());
        assertNull(input.getValue().getVersionID());
    }

    @Test
    void headObjectOfAMissingObjectIsEmpty() {
        when(client.headObject(any(HeadObjectV2Input.class)))
            .thenThrow(new TosServerException(404));

        assertEquals(Optional.empty(), storage().headObject(BUCKET, KEY, ""));
    }

    @Test
    void headObjectFailureIsAStorageFailure() {
        when(client.headObject(any(HeadObjectV2Input.class)))
            .thenThrow(new TosServerException(503, "ServiceUnavailable", "busy", "req-503", "h"));

        ArtifactStorageException exception =
            assertThrows(
                ArtifactStorageException.class, () -> storage().headObject(BUCKET, KEY, ""));

        assertEquals(
            "TOS HeadObject failed: status=503, code=ServiceUnavailable, requestId=req-503",
            exception.getMessage());
    }

    // ---- 预签名：用真的 SDK 客户端，本地计算，不访问网络 ----

    @Test
    void presignedUrlBoundToAVersionNeedsNoHeaders() throws Exception {
        TosArtifactStorage storage = realStorage();
        try {
            PresignedDownload download =
                storage.presignGet(BUCKET, KEY, "version-1", null, Duration.ofMinutes(10));

            URI url = URI.create(download.url());
            Map<String, String> query = query(url);
            assertEquals("https", url.getScheme());
            assertEquals(BUCKET + ".tos-cn-beijing.volces.com", url.getHost());
            assertEquals("/" + KEY, url.getPath());
            assertEquals("version-1", query.get("versionId"));
            assertEquals("600", query.get("X-Tos-Expires"));
            assertTrue(query.containsKey("X-Tos-Signature"));
            assertTrue(query.get("X-Tos-Credential").startsWith(ACCESS_KEY + "/"));
            assertTrue(download.headers().isEmpty());
            assertFalse(download.url().contains(SECRET_KEY));
        } finally {
            storage.destroy();
        }
    }

    /** 没有 VersionId 时，If-Match 是签进地址里的：ETag 不同，签名就不同。 */
    @Test
    void presignedUrlWithoutAVersionSignsTheIfMatchHeader() throws Exception {
        TosArtifactStorage storage = realStorage();
        try {
            Duration ttl = Duration.ofMinutes(10);
            PresignedDownload first = storage.presignGet(BUCKET, KEY, "", "\"etag-1\"", ttl);
            PresignedDownload second = storage.presignGet(BUCKET, KEY, null, "\"etag-2\"", ttl);

            Map<String, String> firstQuery = query(URI.create(first.url()));
            Map<String, String> secondQuery = query(URI.create(second.url()));
            assertEquals(Map.of("If-Match", "\"etag-1\""), first.headers());
            assertEquals(Map.of("If-Match", "\"etag-2\""), second.headers());
            assertFalse(firstQuery.containsKey("versionId"));
            assertTrue(
                firstQuery.get("X-Tos-SignedHeaders").contains("if-match"),
                () -> "If-Match must be a signed header: " + firstQuery.get("X-Tos-SignedHeaders"));
            // 两次签名的时间可能跨过一秒，所以只在时间相同的时候比较签名。
            if (firstQuery.get("X-Tos-Date").equals(secondQuery.get("X-Tos-Date"))) {
                assertNotEquals(
                    firstQuery.get("X-Tos-Signature"), secondQuery.get("X-Tos-Signature"));
            }
        } finally {
            storage.destroy();
        }
    }

    /** 返回值会被日志或异常顺手打印出来，所以 toString() 不带地址。 */
    @Test
    void presignedDownloadDoesNotPrintTheUrl() {
        PresignedDownload download =
            new PresignedDownload(
                "https://bucket.tos-cn-beijing.volces.com/key?X-Tos-Signature=abcdef",
                Map.of("If-Match", "\"etag-1\""));

        assertEquals("PresignedDownload[url=<redacted>, headers=[If-Match]]", download.toString());
    }

    private TosArtifactStorage storage() {
        return new TosArtifactStorage(client, REGION);
    }

    private static TosArtifactStorage realStorage() {
        ArtifactProperties properties = new ArtifactProperties();
        properties.getTos().setEndpoint("https://tos-cn-beijing.volces.com");
        properties.getTos().setRegion(REGION);
        properties.getTos().setAccessKeyId(ACCESS_KEY);
        properties.getTos().setSecretAccessKey(SECRET_KEY);
        return new TosArtifactStorage(properties);
    }

    private static Map<String, String> query(URI url) {
        Map<String, String> query = new LinkedHashMap<>();
        for (String pair : url.getRawQuery().split("&")) {
            int separator = pair.indexOf('=');
            query.put(
                URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8),
                URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
        }
        return query;
    }
}
