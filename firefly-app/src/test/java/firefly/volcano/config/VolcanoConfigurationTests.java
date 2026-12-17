package firefly.volcano.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.artifact.config.ArtifactClientProperties;
import firefly.volcano.bootstrap.BootstrapRenderer;
import firefly.volcano.client.SdkVolcanoEcsClient;
import firefly.volcano.client.VolcanoEcsClient;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** 部署插件的装配：有没有凭据分别是什么样子，以及启动时的几项检查。 */
@ExtendWith(OutputCaptureExtension.class)
class VolcanoConfigurationTests {

    private static final String[] CREDENTIALS = {
        "firefly.volcano.access-key-id=test-ak", "firefly.volcano.secret-access-key=test-sk"
    };

    private final ApplicationContextRunner contextRunner = contextRunner("600000");

    @Test
    void startsWithoutCredentialsAndWithoutAClient() {
        contextRunner.run(
            context -> {
                assertNull(context.getStartupFailure());
                assertEquals(0, context.getBeanNamesForType(VolcanoEcsClient.class).length);
                assertEquals(0, context.getBeanNamesForType(VolcanoDeployLimitsCheck.class).length);
            });
    }

    /** 密钥文件里两个值都是空的，和没有这个文件一样。 */
    @Test
    void treatsBlankCredentialsAsMissing() {
        contextRunner
            .withPropertyValues(
                "firefly.volcano.access-key-id=", "firefly.volcano.secret-access-key=  ")
            .run(
                context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(0, context.getBeanNamesForType(VolcanoEcsClient.class).length);
                });
    }

    @Test
    void createsTheClientWithCredentials() {
        contextRunner
            .withPropertyValues(CREDENTIALS)
            .run(
                context -> {
                    assertNull(context.getStartupFailure());
                    assertInstanceOf(
                        SdkVolcanoEcsClient.class, context.getBean(VolcanoEcsClient.class));
                });
    }

    @Test
    void startupFailsWithOnlyOneCredential() {
        contextRunner
            .withPropertyValues("firefly.volcano.access-key-id=test-ak")
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "secret-access-key must be set together"));
    }

    @Test
    void startupFailsWhenASettingIsInvalid() {
        contextRunner
            .withPropertyValues(CREDENTIALS)
            .withPropertyValues("firefly.volcano.deploy.root-dir=/")
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "firefly.volcano.deploy.root-dir"));
    }

    /** 默认配置下一次部署最长 480 + 60 + 20 + 13 + 10 = 583 秒。 */
    @Test
    void startupFailsWhenADeploymentMayOutliveThePollInterval() {
        contextRunner("583000")
            .withPropertyValues(CREDENTIALS)
            .run(context -> assertNull(context.getStartupFailure()));

        contextRunner("582999")
            .withPropertyValues(CREDENTIALS)
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(),
                        "A deployment may take up to 583s with the configured firefly.volcano and"
                            + " firefly.artifact.service timeouts, which exceeds the Kafka"
                            + " max.poll.interval.ms of 582s"));
    }

    /** 没有配置 max.poll.interval.ms 时，生效的是 Kafka 客户端自己的默认值 300 秒。 */
    @Test
    void usesTheKafkaDefaultWhenThePollIntervalIsNotConfigured() {
        contextRunner(null)
            .withPropertyValues(CREDENTIALS)
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "max.poll.interval.ms of 300s"));
    }

    @Test
    void startupFailsWhenTheLookupAloneMayOutliveThePollInterval() {
        contextRunner
            .withPropertyValues(CREDENTIALS)
            .withPropertyValues("firefly.volcano.deploy.dispatch-lookup-window=10m")
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(), "A deployment may take up to"));
    }

    @Test
    void startupFailsWhenTheLargestScriptDoesNotFitIntoACommand() {
        contextRunner
            .withPropertyValues(CREDENTIALS)
            .withPropertyValues("firefly.volcano.deploy.max-script-bytes=4096")
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(),
                        "firefly.volcano.deploy.max-script-bytes is too large"));
    }

    /** 白名单写错了名字或者层级：不能当作没有限制。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "firefly.volcano.deploy.allowed-instances[0]",
            "firefly.volcano.allowed-instance-ids[0]",
            "firefly.volcano.ecs.allowed-instance-ids",
            "firefly.volcano.deploy.allowed-instance-ids.prod"
        })
    void startupFailsOnAnUnknownSetting(String name) {
        contextRunner
            .withPropertyValues(CREDENTIALS)
            .withPropertyValues(name + "=i-abc123")
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(),
                        "Unknown settings under firefly.volcano: " + name + "\n"));
    }

    /** 环境变量里的 ALLOWED_INSTANCE_IDS 对应的是 allowed.instance.ids，不是白名单。 */
    @Test
    void startupFailsOnAnUnknownEnvironmentVariable() {
        contextRunner
            .withPropertyValues(CREDENTIALS)
            .withInitializer(
                environmentVariable("FIREFLY_VOLCANO_DEPLOY_ALLOWED_INSTANCE_IDS", "i-abc123"))
            .run(
                context ->
                    assertStartupFailure(
                        context.getStartupFailure(),
                        "firefly.volcano.deploy.allowed.instance.ids\n"));
    }

    /**
     * 报错里只有名字：写错名字的可能正是密钥。用 SpringApplication 启动，这样启动失败报告也会打印
     * 出来；Spring 自己的那份报告里有值。
     */
    @Test
    void doesNotPrintTheValueOfAnUnknownSetting(CapturedOutput output) {
        SpringApplication application = new SpringApplication(VolcanoConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);

        assertThrows(
            BeanCreationException.class,
            () ->
                application.run(
                    // 不读取任何配置文件。
                    "--spring.config.location=optional:classpath:/no-such-directory/",
                    "--firefly.volcano.access-key-id=test-ak",
                    "--firefly.volcano.secret-access-key=test-sk",
                    "--firefly.volcano.secret-key=do-not-print-me"));

        String logs = output.getAll();
        assertTrue(
            logs.contains(
                "Unknown settings under firefly.volcano: firefly.volcano.secret-key"),
            logs);
        assertFalse(logs.contains("do-not-print-me"), logs);
    }

    /** application.yaml 里的全部配置项，加上几种等价的写法。 */
    @Test
    void acceptsEveryDocumentedSetting() {
        contextRunner
            .withInitializer(VolcanoConfigurationTests::loadApplicationYaml)
            .withInitializer(
                environmentVariable("FIREFLY_VOLCANO_DEPLOY_KEEPRELEASES", "7"))
            .withPropertyValues(CREDENTIALS)
            .withPropertyValues(
                "firefly.volcano.deploy.allowedInstanceIds[0]=i-abc123",
                "firefly.volcano.deploy.allowedInstanceIds[1]=i-def456",
                "firefly.volcano.ecs.read_timeout=14s")
            .run(
                context -> {
                    assertNull(context.getStartupFailure());
                    VolcanoProperties properties = context.getBean(VolcanoProperties.class);
                    assertEquals(
                        List.of("i-abc123", "i-def456"),
                        properties.getDeploy().getAllowedInstanceIds());
                    assertEquals(7, properties.getDeploy().getKeepReleases());
                    assertEquals(Duration.ofSeconds(14), properties.getEcs().getReadTimeout());
                });
    }

    /** 没有凭据时不做这几项检查。 */
    @Test
    void skipsTheChecksWithoutCredentials() {
        contextRunner("1000")
            .withPropertyValues(
                "firefly.volcano.deploy.max-script-bytes=999999",
                "firefly.volcano.deploy.unknown=1")
            .run(context -> assertNull(context.getStartupFailure()));
    }

    /** 只读取文件里的值，不处理 spring.config.import：它会去找真实的凭据文件。 */
    private static void loadApplicationYaml(ConfigurableApplicationContext context) {
        try {
            new YamlPropertySourceLoader()
                .load("application.yaml", new ClassPathResource("application.yaml"))
                .forEach(source -> context.getEnvironment().getPropertySources().addLast(source));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static ApplicationContextInitializer<ConfigurableApplicationContext>
        environmentVariable(String name, String value) {
        return context ->
            context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                    new SystemEnvironmentPropertySource(
                        "test-systemEnvironment", Map.of(name, value)));
    }

    /** 只装配部署插件的配置这一块，不启动数据库、Kafka 和 Web 层。 */
    private static ApplicationContextRunner contextRunner(String maxPollIntervalMs) {
        Map<String, Object> consumerProperties =
            maxPollIntervalMs == null
                ? Map.of()
                : Map.of(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, maxPollIntervalMs);
        return new ApplicationContextRunner()
            .withUserConfiguration(VolcanoConfiguration.class)
            .withBean(ArtifactClientProperties.class)
            .withBean(BootstrapRenderer.class)
            .withBean(
                ConsumerFactory.class,
                () -> new DefaultKafkaConsumerFactory<>(consumerProperties));
    }

    /** 启动失败，并且原因链里有这段话。 */
    private static void assertStartupFailure(Throwable failure, String expected) {
        assertNotNull(failure, "the context should not have started");
        StringBuilder messages = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            messages.append(current.getMessage()).append('\n');
        }
        assertTrue(messages.toString().contains(expected), messages.toString());
    }
}
