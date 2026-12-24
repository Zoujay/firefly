package firefly.query.dto;

import firefly.bean.vo.response.StageConfigResponse;
import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.model.pipeline.PipelineModel;

import java.util.List;

/**
 * 一条流水线的详情：列表里的那些字段（没有最近一次执行），加上完整的 Stage 和 Job 配置。
 *
 * <p>流水线创建之后不能修改，所以详情不会变。
 *
 * @param stageConfigs 与 GET /pipeline?uuid= 返回的 stageConfigs 完全相同，字段名照旧是大写 ID
 *     （pipelineID、stageID、pluginID、jobConfigID）；部署 Job 的 pluginRaw 里有部署脚本的原文
 */
public record PipelineDetail(
    Long id,
    String uuid,
    String name,
    TriggerOrigin triggerOrigin,
    TriggerModel triggerMode,
    TriggerMatch triggerMatch,
    String branchPattern,
    ArtifactOriginInfo originInfo,
    int stageCount,
    int jobCount,
    int deployJobCount,
    List<StageConfigResponse> stageConfigs) {

    public static PipelineDetail from(
        PipelineModel pipeline,
        ArtifactOriginInfo originInfo,
        int stageCount,
        int jobCount,
        int deployJobCount,
        List<StageConfigResponse> stageConfigs) {
        return new PipelineDetail(
            pipeline.getId(),
            pipeline.getPipelineUUID(),
            pipeline.getPipelineName(),
            pipeline.getTriggerOrigin(),
            pipeline.getTriggerMode(),
            pipeline.getTriggerMatch(),
            pipeline.getBranchPattern(),
            originInfo,
            stageCount,
            jobCount,
            deployJobCount,
            stageConfigs);
    }
}
