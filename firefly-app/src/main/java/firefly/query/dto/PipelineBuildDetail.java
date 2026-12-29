package firefly.query.dto;

import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.constant.TriggerOrigin;
import firefly.model.job.JobBuild;
import firefly.model.job.JobModel;
import firefly.model.stage.StageBuild;
import firefly.model.stage.StageModel;
import firefly.volcano.dto.VolcanoDeploymentsResponse.Deployment;

import java.time.Instant;
import java.util.List;

/**
 * 一次执行的详情：{@link BuildSummary} 的全部字段（名称和顺序都相同），后面是各个 Stage 和部署记录。
 *
 * <p>TEXT Job 除了状态和尝试什么都不记，所以没有输出可返回。
 *
 * @param stages 这次执行的每个 Stage，按 stageOrder 排列
 * @param deployments 部署记录，与 GET /pipeline-builds/{pipelineBuildID}/deployments 里的相同；没有部署
 *     Job 时是空列表
 */
public record PipelineBuildDetail(
    Long id,
    Long pipelineId,
    String pipelineName,
    TriggerOrigin triggerOrigin,
    BuildStatus status,
    Integer executionAttempt,
    BuildTriggerKind triggerKind,
    Instant createdAt,
    Instant startedAt,
    Instant finishedAt,
    BuildSummary.Artifact artifact,
    BuildSummary.Github github,
    List<Stage> stages,
    List<Deployment> deployments) {

    public static PipelineBuildDetail from(
        BuildSummary summary, List<Stage> stages, List<Deployment> deployments) {
        return new PipelineBuildDetail(
            summary.id(),
            summary.pipelineId(),
            summary.pipelineName(),
            summary.triggerOrigin(),
            summary.status(),
            summary.executionAttempt(),
            summary.triggerKind(),
            summary.createdAt(),
            summary.startedAt(),
            summary.finishedAt(),
            summary.artifact(),
            summary.github(),
            stages,
            deployments);
    }

    /**
     * 一个 Stage 在这次执行里的状态。在之前的尝试里已经成功的 Stage 保留那一次的尝试和时间。
     *
     * @param stageId stage_config 的 ID
     * @param status 存下的状态：失败的 Stage 要等正在运行的 Job 都结束才变成 FAILURE，之前一直是 RUNNING
     * @param chains Job 链，结构和顺序与流水线详情的 jobs 相同：链头按 Job ID 从小到大，链内按先后
     */
    public record Stage(
        Long stageId,
        Long stageBuildId,
        String name,
        Integer stageOrder,
        BuildStatus status,
        Integer executionAttempt,
        Instant startedAt,
        Instant finishedAt,
        List<List<Job>> chains) {

        public static Stage from(StageBuild build, StageModel config, List<List<Job>> chains) {
            return new Stage(
                config.getId(),
                build.getId(),
                config.getStageName(),
                config.getStageOrder(),
                build.getStageStatus(),
                build.getExecutionAttempt(),
                UtcTimes.toInstant(build.getStartedAt()),
                UtcTimes.toInstant(build.getFinishedAt()),
                chains);
        }
    }

    /**
     * 一个 Job 在这次执行里的状态。没有轮到的 Job 是 PENDING，两个时间都是 null。
     *
     * @param jobId job_config 的 ID，也就是流水线详情里 jobs[][].id
     */
    public record Job(
        Long jobId,
        Long jobBuildId,
        String name,
        PluginType pluginType,
        BuildStatus status,
        Integer executionAttempt,
        Instant startedAt,
        Instant finishedAt) {

        public static Job from(JobBuild build, JobModel config) {
            return new Job(
                config.getId(),
                build.getId(),
                config.getJobName(),
                PluginType.valueOf(config.getPluginType()),
                build.getJobStatus(),
                build.getExecutionAttempt(),
                UtcTimes.toInstant(build.getStartedAt()),
                UtcTimes.toInstant(build.getFinishedAt()));
        }
    }
}
