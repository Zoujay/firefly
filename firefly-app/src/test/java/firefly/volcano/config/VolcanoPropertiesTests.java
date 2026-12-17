package firefly.volcano.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;

class VolcanoPropertiesTests {

    @Test
    void defaultsMatchTheDesignDocument() {
        VolcanoProperties properties = new VolcanoProperties();

        assertEquals("cn-beijing", properties.getRegion());
        assertEquals("ecs.cn-beijing.volcengineapi.com", properties.getEcsEndpoint());
        assertEquals(Duration.ofSeconds(5), properties.getEcs().getConnectTimeout());
        assertEquals(Duration.ofSeconds(15), properties.getEcs().getReadTimeout());
        assertEquals("/opt/firefly", properties.getDeploy().getRootDir());
        assertEquals(List.of(), properties.getDeploy().getAllowedInstanceIds());
        assertEquals(Duration.ofSeconds(300), properties.getDeploy().getDefaultTimeout());
        assertEquals(Duration.ofSeconds(480), properties.getDeploy().getMaxTimeout());
        assertEquals(Duration.ofSeconds(60), properties.getDeploy().getWaitGrace());
        assertEquals(Duration.ofSeconds(3), properties.getDeploy().getPollInterval());
        assertEquals(Duration.ofSeconds(30), properties.getDeploy().getDispatchLookupWindow());
        assertEquals(2048, properties.getDeploy().getMaxScriptBytes());
        assertEquals(5, properties.getDeploy().getKeepReleases());
    }

    /** 没有凭据时部署功能不可用，其余的配置也就不校验：不做部署的流水线服务照常启动。 */
    @Test
    void ignoresTheOtherSettingsWithoutCredentials() {
        VolcanoProperties properties = new VolcanoProperties();
        properties.setRegion("");
        properties.getDeploy().setRootDir("/");

        assertFalse(properties.isConfigured());
        assertDoesNotThrow(properties::afterPropertiesSet);
    }

    @Test
    void acceptsTheDefaultsWithCredentials() {
        VolcanoProperties properties = configured();

        assertTrue(properties.isConfigured());
        assertDoesNotThrow(properties::afterPropertiesSet);
    }

    @Test
    void rejectsOnlyOneOfTheTwoCredentials() {
        String message =
            "firefly.volcano.access-key-id and firefly.volcano.secret-access-key must be set"
                + " together";
        assertInvalid(properties -> properties.setSecretAccessKey(""), message);
        assertInvalid(properties -> properties.setSecretAccessKey("  "), message);
        assertInvalid(properties -> properties.setSecretAccessKey(null), message);
        assertInvalid(properties -> properties.setAccessKeyId(""), message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "cn beijing", "cn-beijing/", "cn-beijing.evil.example", "-"})
    void rejectsAnInvalidRegion(String region) {
        assertInvalid(
            properties -> properties.setRegion(region),
            "firefly.volcano.region must be a region id such as cn-beijing");
    }

    @Test
    void usesTheConfiguredEndpoint() {
        VolcanoProperties properties = configured();
        properties.getEcs().setEndpoint("ecs.internal.example:8443");

        assertDoesNotThrow(properties::validate);
        assertEquals("ecs.internal.example:8443", properties.getEcsEndpoint());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "https://ecs.cn-beijing.volcengineapi.com",
            "ecs.cn-beijing.volcengineapi.com/",
            "ecs.cn-beijing.volcengineapi.com?x=1",
            "user@ecs.example",
            "ecs.example:port"
        })
    void rejectsAnEndpointThatIsNotAHostName(String endpoint) {
        assertInvalid(
            properties -> properties.getEcs().setEndpoint(endpoint),
            "firefly.volcano.ecs.endpoint must be a host or host:port without a scheme or a"
                + " path");
    }

    @Test
    void rejectsTimeoutsThatAreNotPositive() {
        for (Duration value : Arrays.asList(Duration.ZERO, Duration.ofSeconds(-1), null)) {
            assertInvalid(
                properties -> properties.getEcs().setConnectTimeout(value),
                "firefly.volcano.ecs.connect-timeout must be a positive duration");
            assertInvalid(
                properties -> properties.getEcs().setReadTimeout(value),
                "firefly.volcano.ecs.read-timeout must be a positive duration");
            assertInvalid(
                properties -> properties.getDeploy().setDefaultTimeout(value),
                "firefly.volcano.deploy.default-timeout must be a positive duration");
            assertInvalid(
                properties -> properties.getDeploy().setMaxTimeout(value),
                "firefly.volcano.deploy.max-timeout must be a positive duration");
            assertInvalid(
                properties -> properties.getDeploy().setWaitGrace(value),
                "firefly.volcano.deploy.wait-grace must be a positive duration");
            assertInvalid(
                properties -> properties.getDeploy().setPollInterval(value),
                "firefly.volcano.deploy.poll-interval must be a positive duration");
            assertInvalid(
                properties -> properties.getDeploy().setDispatchLookupWindow(value),
                "firefly.volcano.deploy.dispatch-lookup-window must be a positive duration");
        }
    }

    @Test
    void rejectsCommandTimeoutsOutOfOrder() {
        String message =
            "firefly.volcano.deploy timeouts must satisfy 30s <= default-timeout <= max-timeout"
                + " <= 86400s";
        assertInvalid(
            properties -> properties.getDeploy().setDefaultTimeout(Duration.ofSeconds(29)),
            message);
        assertInvalid(
            properties -> properties.getDeploy().setMaxTimeout(Duration.ofSeconds(299)), message);
        assertInvalid(
            properties -> properties.getDeploy().setMaxTimeout(Duration.ofSeconds(86_401)),
            message);

        VolcanoProperties smallest = configured();
        smallest.getDeploy().setDefaultTimeout(Duration.ofSeconds(30));
        smallest.getDeploy().setMaxTimeout(Duration.ofSeconds(30));
        assertDoesNotThrow(smallest::validate);
    }

    @Test
    void rejectsAPollIntervalShorterThanOneSecond() {
        assertInvalid(
            properties -> properties.getDeploy().setPollInterval(Duration.ofMillis(999)),
            "firefly.volcano.deploy.poll-interval must not be shorter than 1s");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "", "/", "opt/firefly", "/opt/", "//opt", "/opt//firefly", "/opt/fire fly", "/opt/$x",
            "/opt/..", "/../etc", "/opt/./firefly", "/opt/应用", "/opt\n/firefly"
        })
    void rejectsAnInvalidRootDir(String rootDir) {
        assertInvalid(
            properties -> properties.getDeploy().setRootDir(rootDir),
            "firefly.volcano.deploy.root-dir must be an absolute directory other than /, such as"
                + " /opt/firefly");
    }

    @Test
    void limitsTheLengthOfTheRootDir() {
        VolcanoProperties properties = configured();
        properties.getDeploy().setRootDir("/" + "a".repeat(127));
        assertDoesNotThrow(properties::validate);

        properties.getDeploy().setRootDir("/" + "a".repeat(128));
        assertThrows(IllegalStateException.class, properties::validate);
    }

    @Test
    void acceptsDotsInsideARootDirSegment() {
        VolcanoProperties properties = configured();
        properties.getDeploy().setRootDir("/opt/.firefly/v1..2");

        assertDoesNotThrow(properties::validate);
    }

    @Test
    void checksTheAllowedInstanceIds() {
        VolcanoProperties properties = configured();
        assertTrue(properties.getDeploy().isInstanceAllowed("i-any"), "an empty list allows all");

        properties.getDeploy().setAllowedInstanceIds(List.of("i-abc123", "i-def456"));
        assertDoesNotThrow(properties::validate);
        assertTrue(properties.getDeploy().isInstanceAllowed("i-def456"));
        assertFalse(properties.getDeploy().isInstanceAllowed("i-other"));

        assertInvalid(
            invalid -> invalid.getDeploy().setAllowedInstanceIds(List.of("i-abc123", "host-1")),
            "firefly.volcano.deploy.allowed-instance-ids contains an invalid instance id: host-1");
    }

    @Test
    void rejectsAScriptLimitAndAReleaseCountOutOfRange() {
        assertInvalid(
            properties -> properties.getDeploy().setMaxScriptBytes(0),
            "firefly.volcano.deploy.max-script-bytes must be a positive integer");
        for (int value : new int[] {0, -1, 101}) {
            assertInvalid(
                properties -> properties.getDeploy().setKeepReleases(value),
                "firefly.volcano.deploy.keep-releases must be between 1 and 100");
        }
    }

    /** 里面有 SK，所以不能有会把它打印出来的 toString()。 */
    @Test
    void doesNotPrintTheCredentials() {
        String text = configured().toString();

        assertFalse(text.contains("test-ak"), text);
        assertFalse(text.contains("test-sk"), text);
    }

    /**
     * application.yaml 里的值就是设计文档给出的默认值，直接写在文件里，不走环境变量；凭据不在这个
     * 文件里。
     */
    @Test
    void applicationYamlKeepsTheVolcanoSettingsAsPlainValues() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yaml"));
        Properties yamlProperties = yaml.getObject();
        assertNotNull(yamlProperties);

        assertEquals("cn-beijing", value(yamlProperties, "region"));
        assertEquals("", value(yamlProperties, "ecs.endpoint"));
        assertEquals("5s", value(yamlProperties, "ecs.connect-timeout"));
        assertEquals("15s", value(yamlProperties, "ecs.read-timeout"));
        assertEquals("/opt/firefly", value(yamlProperties, "deploy.root-dir"));
        assertEquals("", value(yamlProperties, "deploy.allowed-instance-ids"));
        assertEquals("300s", value(yamlProperties, "deploy.default-timeout"));
        assertEquals("480s", value(yamlProperties, "deploy.max-timeout"));
        assertEquals("60s", value(yamlProperties, "deploy.wait-grace"));
        assertEquals("3s", value(yamlProperties, "deploy.poll-interval"));
        assertEquals("30s", value(yamlProperties, "deploy.dispatch-lookup-window"));
        assertEquals("2048", value(yamlProperties, "deploy.max-script-bytes"));
        assertEquals("5", value(yamlProperties, "deploy.keep-releases"));
        long volcanoKeys =
            yamlProperties.keySet().stream()
                .filter(name -> name.toString().startsWith("firefly.volcano."))
                .count();
        assertEquals(13, volcanoKeys, "no other settings, in particular no credentials");
        assertEquals(
            "optional:file:./firefly-volcano-secret.yaml",
            yamlProperties.get("spring.config.import[1]"));
    }

    private static String value(Properties properties, String name) {
        return String.valueOf(properties.get("firefly.volcano." + name));
    }

    private static VolcanoProperties configured() {
        VolcanoProperties properties = new VolcanoProperties();
        properties.setAccessKeyId("test-ak");
        properties.setSecretAccessKey("test-sk");
        return properties;
    }

    private static void assertInvalid(Consumer<VolcanoProperties> change, String message) {
        VolcanoProperties properties = configured();
        change.accept(properties);

        IllegalStateException exception =
            assertThrows(IllegalStateException.class, properties::validate);

        assertEquals(message, exception.getMessage());
    }
}
