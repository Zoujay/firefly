package firefly.controller.pipelinebuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.controller.ArtifactExceptionHandler;
import firefly.artifact.exception.ArtifactException;
import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.vo.request.PipelineBuildRequest;
import firefly.constant.TriggerOrigin;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.triggerorigin.TriggerOriginPreparer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
class PipelineBuildControllerTests {

    private static final String SELECTION =
        ", \"triggerInput\": {\"artifactName\": \"order-service-1.8.2.jar\"}";

    private MockMvc mockMvc;

    @Mock
    private IPipelineBuildService pipelineBuildService;

    @Mock
    private TriggerOriginPreparer triggerOriginPreparer;

    @InjectMocks
    private PipelineBuildController pipelineBuildController;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc =
            MockMvcBuilders.standaloneSetup(pipelineBuildController)
                .setValidator(validator)
                .setControllerAdvice(new ArtifactExceptionHandler())
                .build();
    }

    /** 事务之外的准备在前，建单事务在后；带进事务的就是准备好的那个 PipelineBuildDto。 */
    @Test
    void preparesTheTriggerBeforeTheBuildTransaction() throws Exception {
        PipelineBuildDto prepared = new PipelineBuildDto().setPipelineID(1001L);
        when(triggerOriginPreparer.prepareTrigger(any())).thenReturn(prepared);
        when(pipelineBuildService.triggerPipeline(prepared)).thenReturn(7L);

        trigger(request(SELECTION))
            .andExpect(status().isOk())
            .andExpect(content().string("7"));

        InOrder inOrder = inOrder(triggerOriginPreparer, pipelineBuildService);
        inOrder.verify(triggerOriginPreparer).prepareTrigger(any());
        inOrder.verify(pipelineBuildService).triggerPipeline(prepared);
    }

    @Test
    void readsTriggerInputFromTheRequest() throws Exception {
        when(triggerOriginPreparer.prepareTrigger(any())).thenReturn(new PipelineBuildDto());

        trigger(request(SELECTION))
            .andExpect(status().isOk());

        ArgumentCaptor<PipelineBuildRequest> captor =
            ArgumentCaptor.forClass(PipelineBuildRequest.class);
        verify(triggerOriginPreparer).prepareTrigger(captor.capture());
        PipelineBuildRequest request = captor.getValue();
        assertEquals(1001L, request.getPipelineId());
        assertEquals(TriggerOrigin.ARTIFACT, request.getTriggerOrigin());
        assertEquals(
            "order-service-1.8.2.jar", request.getTriggerInput().get("artifactName").asText());
    }

    /** 其他触发源不使用 triggerInput，请求里可以不带。 */
    @Test
    void triggerInputIsOptionalInTheRequest() throws Exception {
        when(triggerOriginPreparer.prepareTrigger(any())).thenReturn(new PipelineBuildDto());

        trigger(request("")).andExpect(status().isOk());

        ArgumentCaptor<PipelineBuildRequest> captor =
            ArgumentCaptor.forClass(PipelineBuildRequest.class);
        verify(triggerOriginPreparer).prepareTrigger(captor.capture());
        assertNull(captor.getValue().getTriggerInput());
    }

    @Test
    void theBuildTransactionIsNotStartedWhenThePreparationFails() throws Exception {
        when(triggerOriginPreparer.prepareTrigger(any()))
            .thenThrow(
                new ArtifactException(
                    HttpStatus.BAD_REQUEST,
                    "ARTIFACT_SELECTION_OUT_OF_RANGE",
                    "Artifact is not among the most recent 100"));

        trigger(request(SELECTION))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"))
            .andExpect(jsonPath("$.message").value("Artifact is not among the most recent 100"))
            .andExpect(jsonPath("$.timestamp").exists());

        verifyNoInteractions(pipelineBuildService);
    }

    @Test
    void rejectsARequestWithoutTriggerOrigin() throws Exception {
        String body =
            """
            {
              "pipelineId": 1001,
              "uuid": "%s",
              "triggerModel": "MANUAL",
              "triggerMatch": "ACCURATE"
            }
            """
                .formatted("u".repeat(64));

        trigger(body).andExpect(status().isBadRequest());

        verifyNoInteractions(triggerOriginPreparer, pipelineBuildService);
    }

    private ResultActions trigger(String body) throws Exception {
        return mockMvc.perform(
            post("/manual_trigger/pipeline").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** ARTIFACT 触发源的手动执行请求；triggerInputField 是要追加的字段，空字符串表示不带。 */
    private static String request(String triggerInputField) {
        return """
            {
              "pipelineId": 1001,
              "uuid": "%s",
              "triggerModel": "MANUAL",
              "triggerMatch": "ACCURATE",
              "triggerOrigin": "ARTIFACT"%s
            }
            """
            .formatted("u".repeat(64), triggerInputField);
    }
}
