package firefly.artifact.support;

import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.config.ArtifactClientProperties;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 把流水线服务用的 ArtifactServiceClient 换成一个连到模拟制品库服务上的实例。
 *
 * <p>客户端仍然是真的：请求怎样拼、响应怎样解析、错误怎样映射、入口的"无事务"断言，走的都是正式
 * 代码，用的也是应用自己的 RestClient.Builder 和 ObjectMapper。换掉的只有网络这一层。
 */
@TestConfiguration(proxyBeanMethods = false)
public class MockArtifactServiceConfiguration {

    private final RestClient.Builder builder;
    private final MockRestServiceServer server;

    public MockArtifactServiceConfiguration(RestClient.Builder restClientBuilder) {
        this.builder = restClientBuilder.clone();
        this.server = MockRestServiceServer.bindTo(builder).build();
    }

    @Bean
    public MockArtifactService mockArtifactService(JdbcTemplate jdbcTemplate) {
        return new MockArtifactService(server, jdbcTemplate);
    }

    @Bean
    @Primary
    public ArtifactServiceClient mockedArtifactServiceClient(ObjectMapper objectMapper) {
        ArtifactClientProperties properties = new ArtifactClientProperties();
        properties.getService().setBaseUrl(MockArtifactService.BASE_URL);
        return new ArtifactServiceClient(properties, builder, objectMapper);
    }
}
