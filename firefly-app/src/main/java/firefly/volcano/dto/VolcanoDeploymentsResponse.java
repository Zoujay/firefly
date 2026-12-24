package firefly.volcano.dto;

import firefly.artifact.service.SelectedArtifact;
import firefly.constant.BuildStatus;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 一次构建的部署结果。里面没有部署脚本、命令正文和预签名地址。
 *
 * @param executionAttempt 构建当前的尝试。已经成功的部署不再产生新的记录，所以它的尝试可能比这个小
 * @param artifact 这次构建所选的制品
 * @param deployments 每个部署 Job 每次尝试一条，每个 Job 的第一条是当前的
 */
public record VolcanoDeploymentsResponse(
    Long pipelineBuildId,
    BuildStatus pipelineBuildStatus,
    Integer executionAttempt,
    Artifact artifact,
    List<Deployment> deployments) {

    public record Artifact(
        String repositoryName,
        String artifactName,
        String version,
        boolean snapshot,
        long sizeBytes,
        String sha256) {

        public static Artifact from(SelectedArtifact artifact) {
            return new Artifact(
                artifact.repositoryName(),
                artifact.artifactName(),
                artifact.version(),
                artifact.snapshot(),
                artifact.sizeBytes(),
                artifact.sha256());
        }
    }

    /**
     * @param result phase 不是 FINISHED 时是空字符串
     * @param providerErrorCode 火山返回的原始错误码，没有时是空字符串
     * @param invocationName 还没有尝试发送命令时为 null
     * @param output 脱敏、截断之后的命令输出，没有时为 null；完整的输出在目标机上
     * @param timeoutSeconds 这个部署 Job 配置的超时（volcano_deploy_config.timeout_seconds），控制台
     *     用它判断一次正在进行的部署是不是已经超时
     */
    public record Deployment(
        Long jobBuildId,
        String jobName,
        Integer executionAttempt,
        String instanceId,
        String appName,
        DeployPhase phase,
        String result,
        String errorCode,
        String errorMessage,
        Integer exitCode,
        String providerErrorCode,
        String providerErrorMessage,
        String providerRequestId,
        String invocationName,
        String invocationId,
        String releaseId,
        String output,
        Instant dispatchStartedAt,
        Instant finishedAt,
        Integer timeoutSeconds) {

        public static Deployment from(
            VolcanoDeployBuildEntity build, VolcanoDeployConfigEntity config, String jobName) {
            return new Deployment(
                build.getJobBuildId(),
                jobName,
                build.getExecutionAttempt(),
                config.getInstanceId(),
                config.getAppName(),
                build.getPhase(),
                build.getResult(),
                build.getErrorCode(),
                build.getErrorMessage(),
                build.getExitCode(),
                build.getProviderErrorCode(),
                build.getProviderErrorMessage(),
                build.getProviderRequestId(),
                build.getInvocationName(),
                build.getInvocationId(),
                build.getReleaseId(),
                build.getCommandOutput(),
                toInstant(build.getDispatchStartedAt()),
                toInstant(build.getFinishedAt()),
                config.getTimeoutSeconds());
        }

        private static Instant toInstant(LocalDateTime utc) {
            return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
        }
    }
}
