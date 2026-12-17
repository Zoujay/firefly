package firefly.controller.pipelineconfig;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.controller.ArtifactExceptionHandler;
import firefly.artifact.exception.ArtifactException;
import firefly.service.pipelineconfig.IPipelineConfigService;
import firefly.service.pluginconfig.PluginConfigPreparer;
import firefly.service.triggerorigin.TriggerOriginPreparer;
import firefly.volcano.controller.VolcanoExceptionHandler;
import firefly.volcano.exception.VolcanoException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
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

    @Mock
    private TriggerOriginPreparer triggerOriginPreparer;

    @Mock
    private PluginConfigPreparer pluginConfigPreparer;

    @InjectMocks
    private PipelineConfigController pipelineConfigController;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc =
            MockMvcBuilders.standaloneSetup(pipelineConfigController)
                .setValidator(validator)
                .setControllerAdvice(new ArtifactExceptionHandler(), new VolcanoExceptionHandler())
                .build();
    }

    @Test
    void createPipelineAcceptsAStageWithAtLeastOneJob() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), VALID_JOB_CONFIGS)))
            .andExpect(status().isOk());

        verify(pipelineConfigService).createPipeline(any());
    }

    /** 触发源和 Plugin 的校验可能包含远程调用，必须先于 createPipeline() 的事务。 */
    @Test
    void createPipelineValidatesTheOriginAndThePluginsBeforeTheTransaction() throws Exception {
        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), VALID_JOB_CONFIGS)))
            .andExpect(status().isOk());

        InOrder inOrder =
            inOrder(triggerOriginPreparer, pluginConfigPreparer, pipelineConfigService);
        inOrder.verify(triggerOriginPreparer).validateBeforeCreate(any());
        inOrder.verify(pluginConfigPreparer).validateBeforeCreate(any());
        inOrder.verify(pipelineConfigService).createPipeline(any());
    }

    @Test
    void createPipelineIsNotStartedWhenTheTriggerOriginRejectsTheRequest() throws Exception {
        doThrow(
                new ArtifactException(
                    HttpStatus.NOT_FOUND,
                    "ARTIFACT_REPOSITORY_NOT_FOUND",
                    "Artifact repository was not found"))
            .when(triggerOriginPreparer)
            .validateBeforeCreate(any());

        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), VALID_JOB_CONFIGS)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"))
            .andExpect(jsonPath("$.message").value("Artifact repository was not found"));

        verifyNoInteractions(pluginConfigPreparer, pipelineConfigService);
    }

    @Test
    void createPipelineIsNotStartedWhenAPluginRejectsItsConfig() throws Exception {
        doThrow(
                new VolcanoException(
                    HttpStatus.CONFLICT, "VOLCANO_AGENT_NOT_RUNNING", "The agent is not Running"))
            .when(pluginConfigPreparer)
            .validateBeforeCreate(any());

        createPipeline(pipelineRequest("p".repeat(64), stages("s".repeat(64), VALID_JOB_CONFIGS)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("VOLCANO_AGENT_NOT_RUNNING"))
            .andExpect(jsonPath("$.message").value("The agent is not Running"))
            .andExpect(jsonPath("$.timestamp").exists());

        verifyNoInteractions(pipelineConfigService);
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
