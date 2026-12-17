package firefly.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;

import firefly.artifact.support.ArtifactPipelineIntegrationTestSupport;
import firefly.volcano.client.VolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;

import java.util.Map;

/** 没有配置 AK/SK 的流水线服务：照常启动，只是不能创建含部署 Job 的流水线。 */
class VolcanoNotConfiguredIntegrationTests extends ArtifactPipelineIntegrationTestSupport {

    @Autowired
    private ApplicationContext context;

    @Test
    void rejectsADeployJobWithoutCredentials() throws Exception {
        assertEquals(0, context.getBeanNamesForType(VolcanoEcsClient.class).length);
        Map<String, Long> before = artifactService.rowCounts();
        artifactService.expect(HttpMethod.GET, REPOSITORY_PATH, json(repositoryJson("ACTIVE")));

        expectError(
            createPipeline(
                TestRequests.deployPipeline(uuid64(), originInfo(REPOSITORY_ID, null))),
            503,
            "VOLCANO_NOT_CONFIGURED");

        assertNothingWritten(before);
    }

    /** 请求体沿用部署插件集成测试里的写法；那边的方法只对子类可见。 */
    private abstract static class TestRequests extends VolcanoDeployIntegrationTestSupport {

        static String deployPipeline(String pipelineUUID, String originInfo) {
            return deployPipelineBody(
                pipelineUUID, "ARTIFACT", originInfo, stage(deployJob("order-service")));
        }
    }
}
