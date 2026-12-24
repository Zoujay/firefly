package firefly.query.dto;

import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.constant.BuildStatus;
import firefly.constant.TriggerOrigin;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.pipeline.PipelineModel;
import firefly.model.trigger.GithubTriggerEntity;

import java.time.Instant;

/**
 * 一次执行的概要，执行列表、流水线列表（最近一次执行）和执行详情共用。
 *
 * <p>startedAt 和 finishedAt 描述的是当前这一轮尝试，重试时重新记；createdAt 是触发时间，重试不变。
 *
 * @param pipelineName 流水线的名称
 * @param triggerOrigin 流水线的触发源
 * @param executionAttempt 当前的尝试，第一次执行是 0
 * @param triggerKind 有 GitHub Webhook 的投递记录时是 WEBHOOK，否则是 MANUAL
 * @param createdAt 触发时间；v6 之前、没能从触发记录补上的执行为 null
 * @param startedAt 当前这一轮开始运行的时间；还是 PENDING 时为 null
 * @param finishedAt 当前这一轮结束的时间；还没有结束时为 null
 * @param artifact 触发时所选制品的快照；不是 ARTIFACT 的执行为 null
 * @param github Webhook 带来的事件；不是 Webhook 触发的执行为 null
 */
public record BuildSummary(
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
    Artifact artifact,
    Github github) {

    /**
     * @param pipeline 执行所属的流水线；流水线不会被删除，只有数据不一致时才是 null
     * @param artifactTrigger 这次执行的制品快照，没有时为 null
     * @param webhookTrigger 这次执行的 GitHub Webhook 触发记录（delivery_id 不为 NULL），没有时为 null
     */
    public static BuildSummary from(
        PipelineBuild build,
        PipelineModel pipeline,
        ArtifactTriggerEntity artifactTrigger,
        GithubTriggerEntity webhookTrigger) {
        return new BuildSummary(
            build.getId(),
            build.getPipelineID(),
            pipeline == null ? "" : pipeline.getPipelineName(),
            pipeline == null ? null : pipeline.getTriggerOrigin(),
            build.getPipelineStatus(),
            build.getExecutionAttempt(),
            webhookTrigger == null ? BuildTriggerKind.MANUAL : BuildTriggerKind.WEBHOOK,
            UtcTimes.toInstant(build.getCreatedAt()),
            UtcTimes.toInstant(build.getStartedAt()),
            UtcTimes.toInstant(build.getFinishedAt()),
            artifactTrigger == null ? null : Artifact.from(artifactTrigger),
            webhookTrigger == null ? null : Github.from(webhookTrigger));
    }

    /**
     * 触发时所选制品的快照，之后制品库里的制品被覆盖或删除也不变。
     *
     * @param repositoryId 制品库服务里制品库的 public_id
     * @param repositoryName 触发时制品库的名称
     * @param snapshot 是不是 SNAPSHOT 版本
     */
    public record Artifact(
        String repositoryId,
        String repositoryName,
        String artifactName,
        String uploadName,
        String version,
        boolean snapshot,
        long sizeBytes,
        String sha256) {

        public static Artifact from(ArtifactTriggerEntity trigger) {
            return new Artifact(
                trigger.getRepositoryId(),
                trigger.getRepositoryName(),
                trigger.getArtifactName(),
                trigger.getUploadName(),
                trigger.getVersion(),
                trigger.getSnapshot(),
                trigger.getSizeBytes(),
                trigger.getSha256());
        }
    }

    /**
     * GitHub Webhook 带来的事件。没有 PR 编号：触发记录里没有保存它。
     *
     * @param eventType push 或 pull_request
     * @param action pull_request 的动作，例如 opened、synchronize；push 时为 null
     * @param sourceBranch push 的分支，或者 PR 的源分支
     * @param targetBranch PR 的目标分支；push 时为 null
     * @param headSha 提交的 SHA
     */
    public record Github(
        String eventType,
        String action,
        String sourceBranch,
        String targetBranch,
        String headSha) {

        public static Github from(GithubTriggerEntity trigger) {
            return new Github(
                trigger.getEventType(),
                trigger.getAction(),
                trigger.getSourceBranch(),
                trigger.getTargetBranch(),
                trigger.getHeadSha());
        }
    }
}
