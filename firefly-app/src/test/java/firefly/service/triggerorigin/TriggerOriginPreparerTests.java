package firefly.service.triggerorigin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.bean.dto.BaseTriggerOriginDto;
import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.PipelineConfigDto;
import firefly.bean.dto.message.BaseMessage;
import firefly.bean.vo.request.PipelineBuildRequest;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.pipelineconfig.IPipelineConfigService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@ExtendWith(MockitoExtension.class)
class TriggerOriginPreparerTests {

    @Mock
    private ITriggerOrigin artifactOrigin;

    @Mock
    private ITriggerOrigin volcanoOrigin;

    @Mock
    private IPipelineConfigService pipelineConfigService;

    @Mock
    private IPipelineBuildService pipelineBuildService;

    private TriggerOriginPreparer preparer;

    @BeforeEach
    void setUp() {
        when(artifactOrigin.getTriggerOrigin()).thenReturn(TriggerOrigin.ARTIFACT);
        when(volcanoOrigin.getTriggerOrigin()).thenReturn(TriggerOrigin.VOLCANO);
        preparer =
            new TriggerOriginPreparer(
                List.of(artifactOrigin, volcanoOrigin),
                pipelineConfigService,
                pipelineBuildService);
    }

    @Test
    void validatesWithTheTriggerOriginOfTheRequest() {
        PipelineConfigRequest request = new PipelineConfigRequest();
        request.setTriggerOrigin(TriggerOrigin.ARTIFACT);

        preparer.validateBeforeCreate(request);

        verify(artifactOrigin).validateBeforeCreate(request);
        verify(volcanoOrigin, never()).validateBeforeCreate(any());
    }

    @Test
    void preparesTheTriggerWithTheDtoThatGoesIntoTheBuildTransaction() {
        PipelineBuildRequest request = buildRequest(1001L, TriggerOrigin.ARTIFACT);
        PipelineBuildDto pipelineBuildDto = new PipelineBuildDto().setPipelineID(1001L);
        when(pipelineConfigService.getPipelineConfigDtoByID(1001L))
            .thenReturn(pipeline(1001L, TriggerOrigin.ARTIFACT));
        when(pipelineBuildService.parsePipelineBuildRequest(request)).thenReturn(pipelineBuildDto);

        PipelineBuildDto prepared = preparer.prepareTrigger(request);

        assertSame(pipelineBuildDto, prepared);
        InOrder inOrder = inOrder(pipelineConfigService, artifactOrigin);
        inOrder.verify(pipelineConfigService).getPipelineConfigDtoByID(1001L);
        inOrder.verify(artifactOrigin).prepareTrigger(pipelineBuildDto);
        verify(volcanoOrigin, never()).prepareTrigger(any());
        // 建单不在这里发起：它是下一步，在自己的事务里。
        verify(pipelineBuildService, never()).triggerPipeline(any());
        verify(pipelineBuildService, never()).buildPipeline(any());
    }

    @Test
    void anUnknownPipelineIsNotFound() {
        when(pipelineConfigService.getPipelineConfigDtoByID(404L)).thenReturn(null);

        ResponseStatusException exception =
            assertThrows(
                ResponseStatusException.class,
                () -> preparer.prepareTrigger(buildRequest(404L, TriggerOrigin.ARTIFACT)));

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verify(artifactOrigin, never()).prepareTrigger(any());
        verify(pipelineBuildService, never()).parsePipelineBuildRequest(any());
    }

    /** 请求里的 triggerOrigin 必须与流水线配置一致，不一致是 400，不能落到 500。 */
    @Test
    void aTriggerOriginThatDoesNotMatchThePipelineIsABadRequest() {
        when(pipelineConfigService.getPipelineConfigDtoByID(1001L))
            .thenReturn(pipeline(1001L, TriggerOrigin.ARTIFACT));
        when(pipelineConfigService.getPipelineConfigDtoByID(1002L))
            .thenReturn(pipeline(1002L, TriggerOrigin.VOLCANO));

        ResponseStatusException volcanoOnArtifact =
            assertThrows(
                ResponseStatusException.class,
                () -> preparer.prepareTrigger(buildRequest(1001L, TriggerOrigin.VOLCANO)));
        ResponseStatusException artifactOnVolcano =
            assertThrows(
                ResponseStatusException.class,
                () -> preparer.prepareTrigger(buildRequest(1002L, TriggerOrigin.ARTIFACT)));

        assertEquals(HttpStatus.BAD_REQUEST, volcanoOnArtifact.getStatusCode());
        assertEquals(
            "triggerOrigin does not match the pipeline: expected ARTIFACT, actual VOLCANO",
            volcanoOnArtifact.getReason());
        assertEquals(HttpStatus.BAD_REQUEST, artifactOnVolcano.getStatusCode());
        verify(artifactOrigin, never()).prepareTrigger(any());
        verify(volcanoOrigin, never()).prepareTrigger(any());
        verify(pipelineBuildService, never()).parsePipelineBuildRequest(any());
    }

    @Test
    void failsLoudlyForATriggerOriginWithoutAnImplementation() {
        PipelineConfigRequest request = new PipelineConfigRequest();
        request.setTriggerOrigin(TriggerOrigin.GITHUB);

        assertThrows(IllegalStateException.class, () -> preparer.validateBeforeCreate(request));
    }

    /** 两个事务外的步骤默认什么都不做，所以现有的触发源不受影响。 */
    @Test
    void theHooksDoNothingByDefault() {
        ITriggerOrigin existingOrigin =
            new ITriggerOrigin() {
                @Override
                public TriggerOrigin getTriggerOrigin() {
                    return TriggerOrigin.VOLCANO;
                }

                @Override
                public BaseTriggerOriginDto parseTriggerOrigin(JsonNode triggerOrigin) {
                    throw new AssertionError("must not be called");
                }

                @Override
                public BaseMessage buildMessage(
                    PipelineBuildDto pipelineBuildDto, Long pipelineBuildID) {
                    throw new AssertionError("must not be called");
                }

                @Override
                public Long saveTriggerOrigin(JsonNode triggerOrigin, Long pipelineID) {
                    throw new AssertionError("must not be called");
                }
            };
        PipelineBuildDto pipelineBuildDto = new PipelineBuildDto().setPipelineID(1002L);

        existingOrigin.validateBeforeCreate(new PipelineConfigRequest());
        existingOrigin.prepareTrigger(pipelineBuildDto);

        assertEquals(new PipelineBuildDto().setPipelineID(1002L), pipelineBuildDto);
    }

    private static PipelineBuildRequest buildRequest(Long pipelineID, TriggerOrigin origin) {
        PipelineBuildRequest request = new PipelineBuildRequest();
        request.setPipelineId(pipelineID);
        request.setUuid("u".repeat(64));
        request.setTriggerModel(TriggerModel.MANUAL);
        request.setTriggerMatch(TriggerMatch.ACCURATE);
        request.setTriggerOrigin(origin);
        return request;
    }

    private static PipelineConfigDto pipeline(Long id, TriggerOrigin origin) {
        PipelineConfigDto pipeline = new PipelineConfigDto();
        pipeline.setId(id);
        pipeline.setTriggerOrigin(origin.name());
        return pipeline;
    }
}
