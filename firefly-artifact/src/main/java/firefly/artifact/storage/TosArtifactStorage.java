package firefly.artifact.storage;

import com.volcengine.tos.TOSClientConfiguration;
import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TOSV2ClientBuilder;
import com.volcengine.tos.TosException;
import com.volcengine.tos.TosServerException;
import com.volcengine.tos.auth.StaticCredentials;
import com.volcengine.tos.model.bucket.HeadBucketV2Input;
import com.volcengine.tos.model.bucket.HeadBucketV2Output;
import com.volcengine.tos.model.object.HeadObjectV2Input;
import com.volcengine.tos.model.object.HeadObjectV2Output;
import com.volcengine.tos.model.object.PreSignedURLInput;
import com.volcengine.tos.model.object.PreSignedURLOutput;
import com.volcengine.tos.model.object.PutObjectInput;
import com.volcengine.tos.model.object.PutObjectOutput;
import com.volcengine.tos.transport.TransportConfig;

import firefly.artifact.config.ArtifactProperties;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 用火山引擎 TOS 实现的 {@link ArtifactStorage}。TOS SDK 的类型只出现在这个类里。
 *
 * <p>整个制品库服务只有这一个客户端：一套 AK/SK、一个 Region，都来自配置文件。
 *
 * <p>这里对 TOS 返回的解释（尤其是 HeadBucket 在 Bucket 不存在、无权限、Region 不一致时各
 * 返回什么）是按 SDK 的行为写的，还没有在真实的 TOS 上确认，需要合同测试确认。
 */
@Slf4j
@Component
public class TosArtifactStorage implements ArtifactStorage, DisposableBean {

    private static final String HEADER_IF_MATCH = "If-Match";
    private static final String HEADER_BUCKET_REGION = "x-tos-bucket-region";
    private static final String QUERY_VERSION_ID = "versionId";
    private static final int NOT_FOUND = 404;

    /** 错误消息里引用 Provider 返回的值时，最多保留这么多个字符。 */
    private static final int MAX_PROVIDER_VALUE_LENGTH = 128;

    private final TOSV2 client;
    private final String region;

    @Autowired
    public TosArtifactStorage(ArtifactProperties properties) {
        this(buildClient(properties.getTos()), properties.getTos().getRegion());
    }

    /** 直接给一个现成的客户端，供测试使用。 */
    TosArtifactStorage(TOSV2 client, String region) {
        this.client = client;
        this.region = region;
    }

    private static TOSV2 buildClient(ArtifactProperties.Tos tos) {
        int readTimeoutMillis = Math.toIntExact(tos.getReadTimeout().toMillis());
        TransportConfig transport =
            TransportConfig.builder()
                .connectTimeoutMills(Math.toIntExact(tos.getConnectTimeout().toMillis()))
                .readTimeoutMills(readTimeoutMillis)
                // 配置里没有单独的写超时：等 TOS 读和等 TOS 写用同一个值。
                .writeTimeoutMills(readTimeoutMillis)
                .build();
        TOSClientConfiguration configuration =
            TOSClientConfiguration.builder()
                .endpoint(tos.getEndpoint().trim())
                .region(tos.getRegion().trim())
                .credentials(
                    new StaticCredentials(
                        tos.getAccessKeyId().trim(), tos.getSecretAccessKey().trim()))
                .transportConfig(transport)
                .build();
        return new TOSV2ClientBuilder().build(configuration);
    }

    @Override
    public BucketCheckResult checkBucket(String bucket) {
        try {
            HeadBucketV2Output output =
                client.headBucket(new HeadBucketV2Input().setBucket(bucket));
            return inConfiguredRegion(output.getRegion())
                ? BucketCheckResult.OK
                : BucketCheckResult.REGION_MISMATCH;
        } catch (TosServerException exception) {
            // Bucket 在别的 Region 时，TOS 可能不返回成功，而是在错误响应里带上它所在的 Region。
            if (!inConfiguredRegion(headerValue(exception.getHeader(), HEADER_BUCKET_REGION))) {
                return BucketCheckResult.REGION_MISMATCH;
            }
            if (exception.getStatusCode() == NOT_FOUND) {
                return BucketCheckResult.NOT_FOUND;
            }
            throw failure("HeadBucket", exception);
        } catch (TosException exception) {
            throw failure("HeadBucket", exception);
        }
    }

    /**
     * 这里把请求体的流原样交给 SDK。它不支持 mark/reset，所以 SDK 不会在收到错误响应之后重发
     * 整个请求体：流只能读一遍，重发只会把内容传坏。
     */
    @Override
    public StoredObject putObject(
        String bucket, String key, InputStream content, long contentLength) {
        PutObjectOutput output;
        try {
            output =
                client.putObject(
                    new PutObjectInput()
                        .setBucket(bucket)
                        .setKey(key)
                        .setContent(content)
                        .setContentLength(contentLength));
        } catch (TosException exception) {
            throw failure("PutObject", exception);
        }
        if (!StringUtils.hasText(output.getEtag())) {
            throw new ArtifactStorageException("TOS PutObject returned no ETag", null);
        }
        return new StoredObject(output.getEtag(), nullToEmpty(output.getVersionID()));
    }

    @Override
    public Optional<ObjectMetadata> headObject(String bucket, String key, String versionId) {
        HeadObjectV2Input input = new HeadObjectV2Input().setBucket(bucket).setKey(key);
        if (StringUtils.hasText(versionId)) {
            input.setVersionID(versionId);
        }
        try {
            HeadObjectV2Output output = client.headObject(input);
            return Optional.of(
                new ObjectMetadata(
                    output.getContentLength(),
                    nullToEmpty(output.getEtag()),
                    nullToEmpty(output.getVersionID())));
        } catch (TosServerException exception) {
            if (exception.getStatusCode() == NOT_FOUND) {
                return Optional.empty();
            }
            throw failure("HeadObject", exception);
        } catch (TosException exception) {
            throw failure("HeadObject", exception);
        }
    }

    /**
     * 预签名是本地计算，不访问 TOS。
     *
     * <p>绑定版本时把 versionId 作为查询参数签进地址。不绑定版本时把 If-Match 作为已签名的
     * 请求头：下载方不带这个请求头，或者值不同，签名都对不上。
     */
    @Override
    public PresignedDownload presignGet(
        String bucket, String key, String versionId, String ifMatchEtag, Duration ttl) {
        PreSignedURLInput input =
            new PreSignedURLInput()
                .setHttpMethod("GET")
                .setBucket(bucket)
                .setKey(key)
                .setExpires(ttl.toSeconds());
        Map<String, String> requiredHeaders = new LinkedHashMap<>();
        if (StringUtils.hasText(versionId)) {
            input.setQuery(Map.of(QUERY_VERSION_ID, versionId));
        } else if (StringUtils.hasText(ifMatchEtag)) {
            requiredHeaders.put(HEADER_IF_MATCH, ifMatchEtag);
            input.setHeader(new LinkedHashMap<>(requiredHeaders));
            input.setSignedAllHeaders(true);
        }
        try {
            PreSignedURLOutput output = client.preSignedURL(input);
            return new PresignedDownload(output.getSignedUrl(), requiredHeaders);
        } catch (TosException exception) {
            throw failure("PreSignedURL", exception);
        }
    }

    @Override
    public void destroy() {
        try {
            client.close();
        } catch (IOException exception) {
            log.warn("Failed to close the TOS client", exception);
        }
    }

    /** 没有拿到 Bucket 所在的 Region 时，不认为它不一致。 */
    private boolean inConfiguredRegion(String bucketRegion) {
        return !StringUtils.hasText(bucketRegion) || bucketRegion.trim().equalsIgnoreCase(region);
    }

    private static String headerValue(Map<String, String> headers, String name) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, String> header : headers.entrySet()) {
            if (name.equalsIgnoreCase(header.getKey())) {
                return header.getValue();
            }
        }
        return null;
    }

    /** 只把状态码、Provider 错误码和 RequestId 放进消息；原始异常留在 cause 里，供写日志用。 */
    private static ArtifactStorageException failure(String operation, TosException exception) {
        StringBuilder message = new StringBuilder("TOS ").append(operation).append(" failed");
        if (exception instanceof TosServerException server) {
            message.append(": status=").append(server.getStatusCode());
            appendProviderValue(message, "code", server.getCode());
            appendProviderValue(message, "ec", server.getEc());
            appendProviderValue(message, "requestId", server.getRequestID());
        } else {
            message.append(": no usable response from TOS");
        }
        return new ArtifactStorageException(message.toString(), exception);
    }

    private static void appendProviderValue(StringBuilder message, String name, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        String cleaned = value.replaceAll("[^A-Za-z0-9._:-]", "");
        if (cleaned.length() > MAX_PROVIDER_VALUE_LENGTH) {
            cleaned = cleaned.substring(0, MAX_PROVIDER_VALUE_LENGTH);
        }
        if (!cleaned.isEmpty()) {
            message.append(", ").append(name).append('=').append(cleaned);
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
