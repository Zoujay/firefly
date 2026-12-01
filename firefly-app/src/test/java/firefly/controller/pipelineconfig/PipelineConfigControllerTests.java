package firefly.controller.pipelineconfig;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.service.pipelineconfig.IPipelineConfigService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

@ExtendWith(MockitoExtension.class)
class PipelineConfigControllerTests {

    private static final String VALID_JOB =
        """
            {
              "uuid": "%s",
              "name": "demo-job-one",
              "pluginType": "TEXT",
              "pluginRaw": {"text": "hello-firefly"}
            }
            """
            .formatted("j".repeat(64));

    private static final String VALID_JOB_CONFIGS = "[[" + VALID_JOB + "]]";

    private MockMvc mockMvc;

    @Mock
    private IPipelineConfigService pipelineConfigService;

    @InjectMocks
    private PipelineConfigController pipelineConfigController;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc =
            MockMvcBuilders.standaloneSetup(pipelineConfigController)
                .setValidator(validator)
                .build();
    }

    @Test
    void createPipelineAcceptsAStageWithAtLeastOneJob() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), VALID_JOB_CONFIGS)))
            .andExpect(status().isOk());

        verify(pipelineConfigService).createPipeline(any());
    }

    @Test
    void createPipelineRejectsShortPipelineUuid() throws Exception {
        createPipeline(
                pipelineRequest("test-pipeline001", stages("s".repeat(64), VALID_JOB_CONFIGS)))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineCascadesValidationToStages() throws Exception {
        createPipeline(
                pipelineRequest("p".repeat(64), stages("short-stage-uuid", VALID_JOB_CONFIGS)))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineRejectsAnEmptyStageList() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), "[]")).andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineRejectsAMissingStageList() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), "null")).andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineRejectsAStageWithoutJobChains() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), "[]")))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineRejectsAStageWithMissingJobChains() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), "null")))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineRejectsAStageWhoseOnlyJobChainIsEmpty() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), "[[]]")))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    @Test
    void createPipelineRejectsAnEmptyJobChainNextToAValidOne() throws Exception {
        String jobConfigs = "[[" + VALID_JOB + "], []]";

        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), jobConfigs)))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(pipelineConfigService);
    }

    private ResultActions createPipeline(String body) throws Exception {
        return mockMvc.perform(
            post("/create/pipeline").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** 除 uuid 和 stageConfigs 由调用方给出以外，其余字段都合法的创建请求。 */
    private static String pipelineRequest(String uuid, String stageConfigs) {
        return """
            {
              "uuid": "%s",
              "name": "demo-pipeline",
              "triggerModel": "MANUAL",
              "triggerMatch": "ACCURATE",
              "triggerOrigin": "VOLCANO",
              "originInfo": {},
              "stageConfigs": %s
            }
            """
            .formatted(uuid, stageConfigs);
    }

    /** 只含一个 Stage 的列表：名称合法，uuid 和 jobConfigs 由调用方给出。 */
    private static String stages(String uuid, String jobConfigs) {
        return """
            [
              {
                "uuid": "%s",
                "name": "demo-stage-one",
                "jobConfigs": %s
              }
            ]
            """
            .formatted(uuid, jobConfigs);
    }
}
