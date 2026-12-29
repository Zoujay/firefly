package firefly.query.service;

import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.constant.TriggerOrigin;
import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.dao.triggermessage.IGithubTriggerDao;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.pipeline.PipelineModel;
import firefly.model.trigger.GithubTriggerEntity;
import firefly.query.dto.BuildSummary;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 把执行拼成 {@link BuildSummary}：流水线的名称和触发源、制品快照、GitHub 事件。
 *
 * <p>每张表按 ID 批量读一次，不用 JOIN。制品快照只在 ARTIFACT 流水线的执行里找，GitHub 触发记录只在
 * GITHUB 流水线的执行里找，没有这样的执行时那张表就不读。要在调用方的只读事务里使用。
 */
@Component
public class BuildSummaryAssembler {

    private final IPipelineConfigDao pipelineConfigDao;
    private final ArtifactTriggerDao artifactTriggerDao;
    private final IGithubTriggerDao githubTriggerDao;

    public BuildSummaryAssembler(
        IPipelineConfigDao pipelineConfigDao,
        ArtifactTriggerDao artifactTriggerDao,
        IGithubTriggerDao githubTriggerDao) {
        this.pipelineConfigDao = pipelineConfigDao;
        this.artifactTriggerDao = artifactTriggerDao;
        this.githubTriggerDao = githubTriggerDao;
    }

    /** 顺序与传入的相同。没有执行时什么都不读。 */
    public List<BuildSummary> assemble(List<PipelineBuild> builds) {
        if (builds.isEmpty()) {
            return List.of();
        }
        Map<Long, PipelineModel> pipelines =
            pipelineConfigDao
                .findAllById(builds.stream().map(PipelineBuild::getPipelineID).distinct().toList())
                .stream()
                .collect(Collectors.toMap(PipelineModel::getId, Function.identity()));

        List<Long> artifactBuildIds = idsOfOrigin(builds, pipelines, TriggerOrigin.ARTIFACT);
        Map<Long, ArtifactTriggerEntity> artifactTriggers =
            artifactBuildIds.isEmpty()
                ? Map.of()
                : artifactTriggerDao.findByPipelineBuildIdIn(artifactBuildIds).stream()
                    .collect(
                        Collectors.toMap(
                            ArtifactTriggerEntity::getPipelineBuildId, Function.identity()));

        // 手动执行 GitHub 流水线也有一行触发记录，只是没有 deliveryId，它不算 Webhook 触发。
        List<Long> githubBuildIds = idsOfOrigin(builds, pipelines, TriggerOrigin.GITHUB);
        Map<Long, GithubTriggerEntity> webhookTriggers =
            githubBuildIds.isEmpty()
                ? Map.of()
                : githubTriggerDao.findByPipelineBuildIdIn(githubBuildIds).stream()
                    .filter(trigger -> trigger.getDeliveryId() != null)
                    .collect(
                        Collectors.toMap(
                            GithubTriggerEntity::getPipelineBuildId, Function.identity()));

        return builds.stream()
            .map(
                build ->
                    BuildSummary.from(
                        build,
                        pipelines.get(build.getPipelineID()),
                        artifactTriggers.get(build.getId()),
                        webhookTriggers.get(build.getId())))
            .toList();
    }

    private static List<Long> idsOfOrigin(
        List<PipelineBuild> builds, Map<Long, PipelineModel> pipelines, TriggerOrigin origin) {
        return builds.stream()
            .filter(
                build -> {
                    PipelineModel pipeline = pipelines.get(build.getPipelineID());
                    return pipeline != null && pipeline.getTriggerOrigin() == origin;
                })
            .map(PipelineBuild::getId)
            .toList();
    }
}
