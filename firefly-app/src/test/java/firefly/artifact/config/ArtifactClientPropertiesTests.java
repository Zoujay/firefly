package firefly.artifact.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.client.ArtifactServiceClient;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Properties;
import java.util.function.Consumer;

class ArtifactClientPropertiesTests {

    /** 只装配制品库客户端这一块，不启动数据库和 Web 层；属性值由各个测试给出。 */
    private final ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(ArtifactClientConfiguration.class)
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withBean(ObjectMapper.class, ObjectMapper::new);

    @Test
    void defaultsMatchTheDesignDocument() {
        ArtifactClientProperties properties = new ArtifactClientProperties();

        assertEquals("http://localhost:9998", properties.getService().getBaseUrl());
        assertEquals(Duration.ofSeconds(3), properties.getService().getConnectTimeout());
        assertEquals(Duration.ofSeconds(10), properties.getService().getReadTimeout());
        assertEquals(100, properties.getTrigger().getSelectableLimit());
        assertDoesNotThrow(properties::validate);
    }

    @Test
    void startsWithTheDefaults() {
        contextRunner.run(
            context -> {
                assertNull(context.getStartupFailure());
                assertNotNull(context.getBean(ArtifactServiceClient.class));
                assertEquals(
                    100,
                    context
                        .getBean(ArtifactClientProperties.class)
                        .getTrigger()
                        .getSelectableLimit());
            });
    }

    @Test
    void bindsTheConfiguredValues() {
        contextRunner
            .withPropertyValues(
                "firefly.artifact.service.base-url=https://artifact.internal.example:8443",
                "firefly.artifact.service.connect-timeout=1s",
                "firefly.artifact.service.read-timeout=30s",
                "firefly.artifact.trigger.selectable-limit=1")
            .run(
                context -> {
                    assertNull(context.getStartupFailure());
                    ArtifactClientProperties properties =
                        context.getBean(ArtifactClientProperties.class);
                    assertEquals(
                        "https://artifact.internal.example:8443",
                        properties.getService().getBaseUrl());
                    assertEquals(
                        Duration.ofSeconds(1), properties.getService().getConnectTimeout());
                    assertEquals(Duration.ofSeconds(30), properties.getService().getReadTimeout());
                    assertEquals(1, properties.getTrigger().getSelectableLimit());
                });
    }

    /** selectable-limit 必须是正整数，否则启动失败。 */
    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "-100"})
    void startupFailsWhenTheSelectableLimitIsNotPositive(String limit) {
        contextRunner
            .withPropertyValues("firefly.artifact.trigger.selectable-limit=" + limit)
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(),
                        "firefly.artifact.trigger.selectable-limit must be a positive integer"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.5", "100 artifacts"})
    void startupFailsWhenTheSelectableLimitIsNotAnInteger(String limit) {
        contextRunner
            .withPropertyValues("firefly.artifact.trigger.selectable-limit=" + limit)
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(),
                        "firefly.artifact.trigger.selectable-limit"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "localhost:9998", "ftp://localhost:9998", "http://", "a b"})
    void startupFailsWhenTheBaseUrlIsNotAnHttpUrl(String baseUrl) {
        contextRunner
            .withPropertyValues("firefly.artifact.service.base-url=" + baseUrl)
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "firefly.artifact.service.base-url"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"connect-timeout", "read-timeout"})
    void startupFailsWhenATimeoutIsNotPositive(String name) {
        for (String value : new String[] {"0s", "-1s"}) {
            contextRunner
                .withPropertyValues("firefly.artifact.service." + name + "=" + value)
                .run(
                    context ->
                        assertStartupFailure(
                            context.getStartupFailure(),
                            "firefly.artifact.service." + name + " must be a positive duration"));
        }
    }

    @Test
    void validateRejectsAMissingTimeout() {
        assertInvalid(
            properties -> properties.getService().setReadTimeout(null),
            "firefly.artifact.service.read-timeout must be a positive duration");
        assertInvalid(
            properties -> properties.getService().setConnectTimeout(null),
            "firefly.artifact.service.connect-timeout must be a positive duration");
    }

    /**
     * application.yaml 里的值就是设计文档给出的默认值，并且是直接写在文件里的：这些配置项不走
     * 环境变量。
     */
    @Test
    void applicationYamlKeepsTheArtifactSettingsAsPlainValues() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yaml"));
        Properties properties = yaml.getObject();
        assertNotNull(properties);

        assertEquals("http://localhost:9998", value(properties, "service.base-url"));
        assertEquals("3s", value(properties, "service.connect-timeout"));
        assertEquals("10s", value(properties, "service.read-timeout"));
        assertEquals("100", value(properties, "trigger.selectable-limit"));
        // 不用 stringPropertyNames()：它会漏掉值不是字符串的项（selectable-limit 是整数）。
        long artifactKeys =
            properties.keySet().stream()
                .filter(name -> name.toString().startsWith("firefly.artifact."))
                .count();
        assertEquals(4, artifactKeys, "no other artifact settings, in particular nothing for TOS");
    }

    private static String value(Properties properties, String name) {
        return String.valueOf(properties.get("firefly.artifact." + name));
    }

    private static void assertInvalid(Consumer<ArtifactClientProperties> change, String message) {
        ArtifactClientProperties properties = new ArtifactClientProperties();
        change.accept(properties);

        IllegalStateException exception =
            assertThrows(IllegalStateException.class, properties::validate);

        assertEquals(message, exception.getMessage());
    }

    /** 启动失败，并且原因链里说明了是哪个配置项。 */
    private static void assertStartupFailure(Throwable failure, String expected) {
        assertNotNull(failure, "the context should not have started");
        StringBuilder messages = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            messages.append(current.getMessage()).append('\n');
        }
        assertTrue(messages.toString().contains(expected), messages.toString());
    }
}
