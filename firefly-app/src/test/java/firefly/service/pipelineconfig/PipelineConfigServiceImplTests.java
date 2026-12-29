package firefly.service.pipelineconfig;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

import firefly.bean.dto.JobConfigDto;
import firefly.bean.dto.JobRelationDto;
import firefly.bean.dto.PipelineConfigDto;
import firefly.bean.dto.StageConfigDto;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.bean.vo.response.JobConfigResponse;
import firefly.bean.vo.response.StageConfigResponse;
import firefly.constant.PluginType;
import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.model.pipeline.PipelineModel;
import firefly.service.jobconfig.IJobRelationService;
import firefly.service.jobconfig.impl.JobConfigServiceServiceImpl;
import firefly.service.pipelineconfig.impl.PipelineConfigServiceImpl;
import firefly.service.stageconfig.impl.StageConfigServiceServiceImpl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class PipelineConfigServiceImplTests {

    private static final long PIPELINE_ID = 1L;
    private static final long STAGE_ID = 7L;

    @Mock
    private StageConfigServiceServiceImpl stageConfigService;

    @Mock
    private JobConfigServiceServiceImpl jobConfigService;

    @Mock
    private IJobRelationService jobRelationService;

    @InjectMocks
    private PipelineConfigServiceImpl pipelineConfigService;

    @Test
    void assemblePipelineConfigDtoKeepsNameAndTriggerOriginInTheirOwnFields() {
        PipelineModel pipelineModel =
            new PipelineModel()
                .setId(1L)
                .setPipelineUUID("p".repeat(64))
                .setPipelineName("test-pipeline")
                .setTriggerMode(TriggerModel.MANUAL)
                .setTriggerMatch(TriggerMatch.ACCURATE)
                .setTriggerOrigin(TriggerOrigin.VOLCANO);

        PipelineConfigDto result = pipelineConfigService.assemblePipelineConfigDto(pipelineModel);

        assertAll(
            () -> assertEquals("test-pipeline", result.getName()),
            () -> assertEquals("VOLCANO", result.getTriggerOrigin()));
    }

    @Test
    void assemblePipelineModelSavesAMissingBranchPatternAsEmpty() {
        PipelineConfigRequest request = new PipelineConfigRequest();

        PipelineModel result = pipelineConfigService.assemblePipelineModel(request, -1L);

        assertEquals("", result.getBranchPattern());
    }

    @Test
    void assemblePipelineModelKeepsTheBranchPatternOfTheRequest() {
        PipelineConfigRequest request = new PipelineConfigRequest();
        request.setBranchPattern("release/");

        PipelineModel result = pipelineConfigService.assemblePipelineModel(request, -1L);

        assertEquals("release/", result.getBranchPattern());
    }

    /**
     * 查链头的语句没有 ORDER BY。链头不管按什么顺序查出来，Job 链都按链头 Job 的 ID 从小到大排列（创建时
     * Job 是一条链一条链插入的，这就是创建请求里链的顺序）；链内顺着 next_job_id 走。
     */
    @Test
    void getStageConfigResponsesOrdersTheChainsByTheIdOfTheirHeadJob() {
        StageConfigDto stage =
            new StageConfigDto(STAGE_ID, PIPELINE_ID, "s".repeat(64), "verify", 0);
        List<JobRelationDto> heads =
            List.of(relation(30L, 31L, true), relation(10L, 11L, true), relation(20L, 0L, true));
        List<JobRelationDto> relations = new ArrayList<>(heads);
        relations.add(relation(31L, 0L, false));
        relations.add(relation(11L, 0L, false));
        when(stageConfigService.getStageConfigsByPipelineID(PIPELINE_ID))
            .thenReturn(List.of(stage));
        when(stageConfigService.assembleConfigResponse(any(), any())).thenCallRealMethod();
        when(jobRelationService.getAllHeadJobRelationByStageID(STAGE_ID)).thenReturn(heads);
        when(jobRelationService.getAllJobRelationByStageID(STAGE_ID)).thenReturn(relations);
        when(jobConfigService.getJobConfigByID(anyLong()))
            .thenAnswer(invocation -> jobConfig(invocation.getArgument(0)));
        when(jobConfigService.assembleJobConfigResponse(any())).thenCallRealMethod();

        List<StageConfigResponse> stages =
            pipelineConfigService.getStageConfigResponses(PIPELINE_ID);

        assertEquals(1, stages.size());
        assertEquals(
            List.of(List.of(10L, 11L), List.of(20L), List.of(30L, 31L)),
            stages.getFirst().getJobs().stream()
                .map(chain -> chain.stream().map(JobConfigResponse::getId).toList())
                .toList());
    }

    private static JobRelationDto relation(Long jobId, Long nextJobId, boolean head) {
        return new JobRelationDto()
            .setPipelineID(PIPELINE_ID)
            .setStageID(STAGE_ID)
            .setJobID(jobId)
            .setNextJobID(nextJobId)
            .setIsHeadJob(head);
    }

    private static JobConfigDto jobConfig(Long jobId) {
        return new JobConfigDto(
            jobId, STAGE_ID, "j".repeat(64), "job-" + jobId, PluginType.TEXT, jobId, null);
    }
}
