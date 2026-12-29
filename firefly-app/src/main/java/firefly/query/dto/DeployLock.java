package firefly.query.dto;

import firefly.model.job.JobModel;
import firefly.model.pipeline.PipelineBuild;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;

import java.time.Instant;

/**
 * 这条流水线的一个部署 Job 被另一次部署占着：同一个实例上的同一个应用，有一次正在运行的执行已经发出、或者
 * 正在发出部署命令（任何一条流水线，也包括这一条自己）。
 *
 * <p>这是一个近似：真正的锁是目标机上部署脚本拿的主机锁。
 *
 * @param jobId 这条流水线的部署 Job（job_config 的 ID）
 * @param pipelineBuildId 占着它的那次执行
 * @param pipelineId 占着它的那次执行所属的流水线
 * @param holderJobBuildId 占着它的那个部署 Job 的执行
 * @param holderJobName 占着它的那个部署 Job 的名称
 * @param phase DISPATCHING 或 INVOKED
 * @param dispatchStartedAt 开始发送命令的时间
 */
public record DeployLock(
    Long jobId,
    String jobName,
    String instanceId,
    String appName,
    Long pipelineBuildId,
    Long pipelineId,
    Long holderJobBuildId,
    String holderJobName,
    DeployPhase phase,
    Instant dispatchStartedAt) {

    /**
     * @param job 这条流水线的部署 Job
     * @param jobConfig 它的部署配置
     * @param holder 占着同一个实例和应用的部署记录
     * @param holderBuild 那条部署记录所属的执行
     */
    public static DeployLock from(
        JobModel job,
        VolcanoDeployConfigEntity jobConfig,
        VolcanoDeployBuildEntity holder,
        PipelineBuild holderBuild,
        String holderJobName) {
        return new DeployLock(
            job.getId(),
            job.getJobName(),
            jobConfig.getInstanceId(),
            jobConfig.getAppName(),
            holder.getPipelineBuildId(),
            holderBuild.getPipelineID(),
            holder.getJobBuildId(),
            holderJobName,
            holder.getPhase(),
            UtcTimes.toInstant(holder.getDispatchStartedAt()));
    }
}
