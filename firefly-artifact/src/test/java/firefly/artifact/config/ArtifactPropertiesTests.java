package firefly.artifact.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.function.Consumer;

class ArtifactPropertiesTests {

    private static final String ACCESS_KEY = "AKLTtest-access-key-0123456789";
    private static final String SECRET_KEY = "test-secret-key-must-never-be-printed==";

    /** 只装配配置类，不启动数据库和 Web 层；属性值全部由测试给出，不读 application.yaml。 */
    private final ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(ArtifactConfiguration.class)
            .withPropertyValues(
                "firefly.artifact.tos.endpoint=https://tos-cn-beijing.volces.com",
                "firefly.artifact.tos.region=cn-beijing");

    @Test
    void defaultsMatchTheDesignDocument() {
        ArtifactProperties properties = new ArtifactProperties();

        assertEquals(DataSize.ofGigabytes(1), properties.getUpload().getMaxSize());
        assertEquals(1024L * 1024 * 1024, properties.getUpload().getMaxSize().toBytes());
        assertEquals(4, properties.getUpload().getMaxConcurrent());
        assertEquals(Duration.ofMinutes(10), properties.getDownload().getPresignTtl());
        assertEquals(Duration.ofSeconds(3), properties.getTos().getConnectTimeout());
        assertEquals(Duration.ofSeconds(60), properties.getTos().getReadTimeout());
    }

    @Test
    void acceptsACompleteConfiguration() {
        assertDoesNotThrow(() -> valid().validate());
    }

    @Test
    void startsWhenCredentialsAreConfigured() {
        contextRunner
            .withPropertyValues(
                "firefly.artifact.tos.access-key-id=" + ACCESS_KEY,
                "firefly.artifact.tos.secret-access-key=" + SECRET_KEY,
                "firefly.artifact.upload.max-size=2GB",
                "firefly.artifact.upload.max-concurrent=8",
                "firefly.artifact.download.presign-ttl=15m",
                "firefly.artifact.tos.read-timeout=90s")
            .run(
                context -> {
                    assertNull(context.getStartupFailure());
                    ArtifactProperties properties = context.getBean(ArtifactProperties.class);
                    assertEquals(DataSize.ofGigabytes(2), properties.getUpload().getMaxSize());
                    assertEquals(8, properties.getUpload().getMaxConcurrent());
                    assertEquals(
                        Duration.ofMinutes(15), properties.getDownload().getPresignTtl());
                    assertEquals(Duration.ofSeconds(90), properties.getTos().getReadTimeout());
                    assertEquals(ACCESS_KEY, properties.getTos().getAccessKeyId());
                    assertEquals(SECRET_KEY, properties.getTos().getSecretAccessKey());
                });
    }

    /** firefly-artifact-secret.yaml 不存在时，AK/SK 都是空的。 */
    @Test
    void startupFailsWithoutCredentials() {
        contextRunner.run(
            context ->
                assertStartupFailure(
                    context.getStartupFailure(), "firefly.artifact.tos.access-key-id"));
    }

    @Test
    void startupFailsWithoutSecretKey() {
        contextRunner
            .withPropertyValues("firefly.artifact.tos.access-key-id=" + ACCESS_KEY)
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "firefly.artifact.tos.secret-access-key"));
    }

    @Test
    void startupFailsWithBlankAccessKey() {
        contextRunner
            .withPropertyValues(
                "firefly.artifact.tos.access-key-id=   ",
                "firefly.artifact.tos.secret-access-key=" + SECRET_KEY)
            .run(
                context -> {
                    Throwable failure = context.getStartupFailure();
                    assertStartupFailure(failure, "firefly.artifact.tos.access-key-id");
                    assertFalse(stackTraceText(failure).contains(SECRET_KEY));
                });
    }

    /** Spring 的 5GB 是 5 GiB，比 TOS 单次 PutObject 的上限大。 */
    @Test
    void startupFailsWhenMaxSizeExceedsFiveGigabytes() {
        contextRunner
            .withPropertyValues(
                "firefly.artifact.tos.access-key-id=" + ACCESS_KEY,
                "firefly.artifact.tos.secret-access-key=" + SECRET_KEY,
                "firefly.artifact.upload.max-size=5GB")
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "firefly.artifact.upload.max-size"));
    }

    @Test
    void maxSizeMayBeExactlyFiveDecimalGigabytes() {
        ArtifactProperties atLimit = valid();
        atLimit.getUpload().setMaxSize(DataSize.ofBytes(5_000_000_000L));
        assertDoesNotThrow(atLimit::validate);

        assertInvalid(
            properties -> properties.getUpload().setMaxSize(DataSize.ofBytes(5_000_000_001L)),
            "firefly.artifact.upload.max-size");
        assertInvalid(
            properties -> properties.getUpload().setMaxSize(DataSize.ofBytes(0)),
            "firefly.artifact.upload.max-size");
        assertInvalid(
            properties -> properties.getUpload().setMaxSize(null),
            "firefly.artifact.upload.max-size");
    }

    @Test
    void rejectsOtherInvalidValues() {
        assertInvalid(
            properties -> properties.getUpload().setMaxConcurrent(0),
            "firefly.artifact.upload.max-concurrent");
        assertInvalid(
            properties -> properties.getDownload().setPresignTtl(Duration.ZERO),
            "firefly.artifact.download.presign-ttl");
        assertInvalid(
            properties -> properties.getDownload().setPresignTtl(Duration.ofMillis(500)),
            "firefly.artifact.download.presign-ttl");
        assertInvalid(
            properties ->
                properties.getDownload().setPresignTtl(Duration.ofDays(7).plusSeconds(1)),
            "firefly.artifact.download.presign-ttl");
        assertInvalid(
            properties -> properties.getTos().setEndpoint(""), "firefly.artifact.tos.endpoint");
        assertInvalid(
            properties -> properties.getTos().setEndpoint("http://tos-cn-beijing.volces.com"),
            "firefly.artifact.tos.endpoint");
        assertInvalid(
            properties -> properties.getTos().setEndpoint("tos-cn-beijing.volces.com"),
            "firefly.artifact.tos.endpoint");
        assertInvalid(
            properties -> properties.getTos().setEndpoint("https://"),
            "firefly.artifact.tos.endpoint");
        assertInvalid(
            properties -> properties.getTos().setRegion(" "), "firefly.artifact.tos.region");
        assertInvalid(
            properties -> properties.getTos().setSecretAccessKey(""),
            "firefly.artifact.tos.secret-access-key");
        assertInvalid(
            properties -> properties.getTos().setConnectTimeout(Duration.ZERO),
            "firefly.artifact.tos.connect-timeout");
        assertInvalid(
            properties -> properties.getTos().setReadTimeout(Duration.ofSeconds(-1)),
            "firefly.artifact.tos.read-timeout");
    }

    @Test
    void presignTtlMayBeUpToSevenDays() {
        ArtifactProperties properties = valid();
        properties.getDownload().setPresignTtl(Duration.ofDays(7));

        assertDoesNotThrow(properties::validate);
    }

    /** 这个类没有 toString()，校验失败的消息里也只有配置项的名字。 */
    @Test
    void neverPrintsTheCredentials() {
        ArtifactProperties properties = valid();

        assertFalse(properties.toString().contains(SECRET_KEY));
        assertFalse(properties.toString().contains(ACCESS_KEY));
        assertFalse(properties.getTos().toString().contains(SECRET_KEY));
        assertFalse(properties.getTos().toString().contains(ACCESS_KEY));

        properties.getTos().setEndpoint("http://insecure.example");
        IllegalStateException exception =
            assertThrows(IllegalStateException.class, properties::validate);
        assertFalse(exception.getMessage().contains(SECRET_KEY));
        assertFalse(exception.getMessage().contains(ACCESS_KEY));
    }

    private static ArtifactProperties valid() {
        ArtifactProperties properties = new ArtifactProperties();
        properties.getTos().setEndpoint("https://tos-cn-beijing.volces.com");
        properties.getTos().setRegion("cn-beijing");
        properties.getTos().setAccessKeyId(ACCESS_KEY);
        properties.getTos().setSecretAccessKey(SECRET_KEY);
        return properties;
    }

    private static void assertInvalid(Consumer<ArtifactProperties> change, String propertyName) {
        ArtifactProperties properties = valid();
        change.accept(properties);

        IllegalStateException exception =
            assertThrows(IllegalStateException.class, properties::validate);
        assertTrue(
            exception.getMessage().contains(propertyName),
            () -> "Expected the message to name " + propertyName + ": " + exception.getMessage());
    }

    private static void assertStartupFailure(Throwable failure, String propertyName) {
        assertNotNull(failure, "The context must fail to start");
        assertTrue(
            stackTraceText(failure).contains(propertyName),
            () -> "Expected the failure to name " + propertyName + ": " + failure);
    }

    /** 整条异常链上的消息。 */
    private static String stackTraceText(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            text.append(current).append('\n');
        }
        return text.toString();
    }
}
