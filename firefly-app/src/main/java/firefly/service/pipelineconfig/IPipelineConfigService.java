package firefly.service.pipelineconfig;

import firefly.bean.dto.PipelineConfigDto;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.bean.vo.response.PipelineConfigResponse;
import firefly.bean.vo.response.StageConfigResponse;
import firefly.model.pipeline.PipelineModel;

import java.util.List;

public interface IPipelineConfigService {

    String createPipeline(PipelineConfigRequest pipelineConfigRequest);

    PipelineConfigResponse getPipelineConfigByUUID(String pipelineUUID);

    /**
     * 一条流水线的 Stage 和 Job 链，GET /pipeline 和 GET /api/pipelines/{pipelineId} 共用，两个接口因此总是
     * 一致。Stage 按 stageOrder 排列；每个 Stage 里的 Job 链按链头 Job 的 ID 从小到大排列，链内顺着
     * next_job_id 走。
     */
    List<StageConfigResponse> getStageConfigResponses(Long pipelineID);

    PipelineConfigDto getPipelineConfigDtoByID(Long pipelineID);

    PipelineConfigDto assemblePipelineConfigDto(PipelineModel pipelineModel);

    PipelineConfigResponse assemblePipelineConfigResponse(
        PipelineConfigDto pipelineConfigDto, List<StageConfigResponse> stageConfigResponses);

    PipelineModel assemblePipelineModel(PipelineConfigRequest request, Long originID);
}
