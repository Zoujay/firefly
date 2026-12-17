package firefly.volcano.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** 有一个 VolcanoEcsClient 就等于配置了凭据：部署功能可用，但命令都发给假的云助手。 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeVolcanoEcsConfiguration {

    @Bean
    FakeVolcanoEcsClient fakeVolcanoEcsClient() {
        return new FakeVolcanoEcsClient();
    }
}
