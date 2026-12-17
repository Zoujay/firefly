package firefly.volcano.config;

import firefly.artifact.config.ArtifactClientProperties;
import firefly.volcano.bootstrap.BootstrapRenderer;
import firefly.volcano.client.SdkVolcanoEcsClient;
import firefly.volcano.client.VolcanoEcsClient;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.ConsumerFactory;

import java.time.Duration;

/**
 * 部署插件的装配。没有配置 AK/SK 时，下面的 Bean 都不存在，应用照常启动；使用 VolcanoEcsClient
 * 的地方通过 ObjectProvider 判断部署功能是否可用。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(VolcanoProperties.class)
public class VolcanoConfiguration {

    /** Kafka 客户端自己的默认值，没有配置 max.poll.interval.ms 时生效。 */
    private static final int KAFKA_DEFAULT_MAX_POLL_INTERVAL_MS = 300_000;

    @Bean
    @Conditional(VolcanoCredentialsCondition.class)
    public VolcanoEcsClient volcanoEcsClient(VolcanoProperties properties) {
        return SdkVolcanoEcsClient.create(properties);
    }

    @Bean
    @Conditional(VolcanoCredentialsCondition.class)
    VolcanoPropertyNamesCheck volcanoPropertyNamesCheck(Environment environment) {
        return new VolcanoPropertyNamesCheck(environment);
    }

    @Bean
    @Conditional(VolcanoCredentialsCondition.class)
    public VolcanoDeployLimitsCheck volcanoDeployLimitsCheck(
        VolcanoProperties properties,
        ArtifactClientProperties artifactProperties,
        ConsumerFactory<?, ?> consumerFactory,
        BootstrapRenderer bootstrapRenderer) {
        return new VolcanoDeployLimitsCheck(
            properties, artifactProperties, maxPollInterval(consumerFactory), bootstrapRenderer);
    }

    private static Duration maxPollInterval(ConsumerFactory<?, ?> consumerFactory) {
        Object value =
            consumerFactory
                .getConfigurationProperties()
                .get(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG);
        return Duration.ofMillis(
            value == null
                ? KAFKA_DEFAULT_MAX_POLL_INTERVAL_MS
                : Long.parseLong(value.toString().trim()));
    }
}
