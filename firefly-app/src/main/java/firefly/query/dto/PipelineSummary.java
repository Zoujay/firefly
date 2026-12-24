package firefly.query.dto;

import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.model.pipeline.PipelineModel;

/**
 * 流水线列表里的一条流水线。
 *
 * @param uuid 创建时给的 64 个字符的 UUID
 * @param triggerMode 创建请求里的 triggerModel
 * @param branchPattern 分支规则，没有时是空字符串
 * @param originInfo ARTIFACT 流水线的制品库和上传名；GITHUB 和 VOLCANO 流水线为 null（后者只有 AK/SK）
 * @param stageCount Stage 的数量
 * @param jobCount 全部 Stage 里 Job 的数量
 * @param deployJobCount 其中 VOLCANO_DEPLOY Job 的数量
 * @param latestBuild ID 最大的那一次执行；还没有执行过时为 null
 */
public record PipelineSummary(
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
    BuildSummary latestBuild) {

    public static PipelineSummary from(
        PipelineModel pipeline,
        ArtifactOriginInfo originInfo,
        int stageCount,
        int jobCount,
        int deployJobCount,
        BuildSummary latestBuild) {
        return new PipelineSummary(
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
            latestBuild);
    }
}
