package firefly.controller.pipelineconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

/**
 * 通过真实的 Controller、Service 和数据库证明：创建 Pipeline 时可以不带 branchPattern。
 *
 * <p>修复之前，README 里的创建示例（没有 branchPattern）会把 NULL 写进不允许为 NULL 的
 * branch_pattern 列，接口返回 500。
 */
@FireflyIntegrationTest
@AutoConfigureMockMvc
class PipelineBranchPatternIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private IPipelineConfigDao pipelineConfigDao;

    @Test
    void createsThePipelineOfTheReadmeExampleWithoutBranchPattern() throws Exception {
        String pipelineUUID = uuid64();

        createPipeline(readmeExample(pipelineUUID, "")).andExpect(status().isOk());

        assertEquals(
            "", pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getBranchPattern());
        mockMvc.perform(get("/pipeline").param("uuid", pipelineUUID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.branchPattern").value(""));
    }

    @Test
    void savesAnExplicitNullBranchPatternAsEmpty() throws Exception {
        String pipelineUUID = uuid64();

        createPipeline(readmeExample(pipelineUUID, "\"branchPattern\": null,"))
            .andExpect(status().isOk());

        assertEquals(
            "", pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getBranchPattern());
    }

    @Test
    void keepsTheBranchPatternOfTheRequest() throws Exception {
        String pipelineUUID = uuid64();

        createPipeline(readmeExample(pipelineUUID, "\"branchPattern\": \"release/\","))
            .andExpect(status().isOk());

        assertEquals(
            "release/",
            pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID).getBranchPattern());
        mockMvc.perform(get("/pipeline").param("uuid", pipelineUUID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.branchPattern").value("release/"));
    }

    private ResultActions createPipeline(String body) throws Exception {
        return mockMvc.perform(
            post("/create/pipeline").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /**
     * README 里的创建示例。UUID 换成随机值，避免和共用同一个数据库的其他测试冲突；
     * branchPatternField 是要插入的 branchPattern 字段，传空字符串表示请求里不带这个字段。
     */
    private static String readmeExample(String pipelineUUID, String branchPatternField) {
        return """
            {
              "uuid": "%s",
              "name": "demo-pipeline",
              "triggerModel": "MANUAL",
              "triggerMatch": "ACCURATE",
              "triggerOrigin": "VOLCANO",
              %s
              "originInfo": {
                "ak": "<volcano-access-key>",
                "sk": "<volcano-secret-key>"
              },
              "stageConfigs": [{
                "uuid": "%s",
                "name": "demo-stage-one",
                "jobConfigs": [[{
                  "uuid": "%s",
                  "name": "demo-job-one",
                  "pluginType": "TEXT",
                  "pluginRaw": {"text": "hello-firefly"}
                }]]
              }]
            }
            """
            .formatted(pipelineUUID, branchPatternField, uuid64(), uuid64());
    }

    /** 64 个字符的随机 UUID。 */
    private static String uuid64() {
        return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
    }
}
