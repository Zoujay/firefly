package firefly.artifact.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ArtifactProperties.class)
public class ArtifactConfiguration {

    /** 所有时间都按 UTC 取，落库时也按 UTC 保存。 */
    @Bean
    public Clock artifactClock() {
        return Clock.systemUTC();
    }
}
