package firefly.artifact.config;

import lombok.Getter;
import lombok.Setter;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;

import java.net.URI;
import java.time.Duration;

/**
 * 制品库服务的配置项（firefly.artifact.*）。
 *
 * <p>所有的值都直接写在配置文件里。不合法的配置在启动时就报错，而不是等到第一次上传或第一次
 * 访问 TOS 时才暴露。
 *
 * <p>这个类有意不生成 toString()：里面有 SK，不能被顺手打进日志。
 */
@Getter
@ConfigurationProperties("firefly.artifact")
public class ArtifactProperties implements InitializingBean {

    /**
     * 单个制品的大小上限不得超过这个值。TOS 的 PutObject 单次上传有上限，官方文档有 5GB 和
     * 5GiB 两种写法，这里按较小的 5 GB（十进制）取。
     */
    public static final long MAX_UPLOAD_BYTES = 5_000_000_000L;

    /** 预签名地址的有效期上限。 */
    public static final Duration MAX_PRESIGN_TTL = Duration.ofDays(7);

    private final Upload upload = new Upload();
    private final Download download = new Download();
    private final Tos tos = new Tos();

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    /** 校验全部配置项；有问题时抛出异常，让启动失败。错误消息里不带 AK/SK 的值。 */
    public void validate() {
        DataSize maxSize = upload.getMaxSize();
        if (maxSize == null || maxSize.toBytes() <= 0) {
            throw invalid("firefly.artifact.upload.max-size must be positive");
        }
        if (maxSize.toBytes() > MAX_UPLOAD_BYTES) {
            throw invalid(
                "firefly.artifact.upload.max-size must not exceed "
                    + MAX_UPLOAD_BYTES
                    + " bytes (5 GB), the limit of a single TOS PutObject");
        }
        if (upload.getMaxConcurrent() < 1) {
            throw invalid("firefly.artifact.upload.max-concurrent must be at least 1");
        }

        Duration presignTtl = download.getPresignTtl();
        if (presignTtl == null || presignTtl.toSeconds() < 1) {
            throw invalid("firefly.artifact.download.presign-ttl must be at least 1 second");
        }
        if (presignTtl.compareTo(MAX_PRESIGN_TTL) > 0) {
            throw invalid("firefly.artifact.download.presign-ttl must not exceed 7 days");
        }

        if (!StringUtils.hasText(tos.getEndpoint())) {
            throw invalid("firefly.artifact.tos.endpoint must not be blank");
        }
        URI endpoint;
        try {
            endpoint = URI.create(tos.getEndpoint().trim());
        } catch (IllegalArgumentException exception) {
            throw invalid("firefly.artifact.tos.endpoint is not a valid URL");
        }
        if (!"https".equalsIgnoreCase(endpoint.getScheme())
            || !StringUtils.hasText(endpoint.getHost())) {
            throw invalid("firefly.artifact.tos.endpoint must be an https URL");
        }
        if (!StringUtils.hasText(tos.getRegion())) {
            throw invalid("firefly.artifact.tos.region must not be blank");
        }
        if (!StringUtils.hasText(tos.getAccessKeyId())) {
            throw invalid("firefly.artifact.tos.access-key-id must not be blank");
        }
        if (!StringUtils.hasText(tos.getSecretAccessKey())) {
            throw invalid("firefly.artifact.tos.secret-access-key must not be blank");
        }
        requireTimeout("firefly.artifact.tos.connect-timeout", tos.getConnectTimeout());
        requireTimeout("firefly.artifact.tos.read-timeout", tos.getReadTimeout());
    }

    private static void requireTimeout(String name, Duration timeout) {
        if (timeout == null || timeout.toMillis() < 1 || timeout.toMillis() > Integer.MAX_VALUE) {
            throw invalid(name + " must be a positive duration");
        }
    }

    private static IllegalStateException invalid(String message) {
        return new IllegalStateException(message);
    }

    @Getter
    @Setter
    public static class Upload {

        /** 单个制品的大小上限；1GB 表示 1 GiB。 */
        private DataSize maxSize = DataSize.ofGigabytes(1);

        /** 同时进行的上传数量上限，超过时直接拒绝，不排队。 */
        private int maxConcurrent = 4;
    }

    @Getter
    @Setter
    public static class Download {

        /** 预签名下载地址的有效期。 */
        private Duration presignTtl = Duration.ofMinutes(10);
    }

    @Getter
    @Setter
    public static class Tos {

        /** TOS 的 Endpoint，只允许 https；预签名地址用的也是它。 */
        private String endpoint = "";

        /** 所有制品库的 Bucket 都必须在这个 Region 里。 */
        private String region = "";

        /** 来自不提交到代码仓库的 firefly-artifact-secret.yaml。 */
        private String accessKeyId = "";

        /** 来自不提交到代码仓库的 firefly-artifact-secret.yaml。 */
        private String secretAccessKey = "";

        private Duration connectTimeout = Duration.ofSeconds(3);
        private Duration readTimeout = Duration.ofSeconds(60);
    }
}
