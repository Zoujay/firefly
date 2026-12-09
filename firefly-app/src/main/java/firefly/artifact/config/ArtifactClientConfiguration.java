package firefly.artifact.config;

import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.client.ArtifactServiceClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ArtifactClientProperties.class)
public class ArtifactClientConfiguration {

    /**
     * 调用制品库服务的客户端。
     *
     * <p>连接超时和读取超时来自配置，放在请求工厂上。制品库服务是内部服务，不应该重定向；这里
     * 不跟随重定向，免得把请求（包括取下载地址的请求）转发到别的地址。
     */
    @Bean
    public ArtifactServiceClient artifactServiceClient(
        ArtifactClientProperties properties,
        RestClient.Builder restClientBuilder,
        ObjectMapper objectMapper) {
        ArtifactClientProperties.Service service = properties.getService();
        ClientHttpRequestFactorySettings settings =
            ClientHttpRequestFactorySettings.defaults()
                .withConnectTimeout(service.getConnectTimeout())
                .withReadTimeout(service.getReadTimeout())
                .withRedirects(ClientHttpRequestFactorySettings.Redirects.DONT_FOLLOW);
        RestClient.Builder builder =
            restClientBuilder
                .clone()
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings));
        return new ArtifactServiceClient(properties, builder, objectMapper);
    }
}
