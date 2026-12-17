package firefly.volcano.plugin;

import firefly.artifact.service.ArtifactDeliveryService;
import firefly.artifact.service.ArtifactDownload;
import firefly.artifact.service.SelectedArtifact;
import firefly.volcano.bootstrap.BootstrapInput;
import firefly.volcano.bootstrap.BootstrapRenderer;
import firefly.volcano.client.RunCommandSpec;
import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.ArtifactHandling;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;
import firefly.volcano.service.DeployRecord;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 准备一次部署的命令：核对实例，取得制品快照和下载地址，渲染 Bootstrap。
 *
 * <p>这里不改部署记录，也不联系目标实例，所以任何一步失败都说明命令没有发出。里面有一次远程调用
 * （向制品库服务取下载地址），必须在事务之外调用。
 */
@Component
class DeployCommandFactory {

    private static final DateTimeFormatter RELEASE_TIME =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final ArtifactDeliveryService artifactDeliveryService;
    private final BootstrapRenderer bootstrapRenderer;
    private final VolcanoProperties properties;
    private final Clock clock;

    DeployCommandFactory(
        ArtifactDeliveryService artifactDeliveryService,
        BootstrapRenderer bootstrapRenderer,
        VolcanoProperties properties,
        Clock clock) {
        this.artifactDeliveryService = artifactDeliveryService;
        this.bootstrapRenderer = bootstrapRenderer;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 准备好、但还没有发送的命令。
     *
     * @param releaseId 目标机上的发布目录名
     */
    record DeployCommand(RunCommandSpec spec, String releaseId) {

    }

    /**
     * @throws VolcanoException 实例不允许部署、没有制品快照，或者命令渲染不出来
     * @throws firefly.artifact.exception.ArtifactException 取不到下载地址，错误码来自制品库服务
     */
    DeployCommand prepare(DeployRecord record) {
        VolcanoDeployBuildEntity build = record.build();
        VolcanoDeployConfigEntity config = record.config();
        // 创建流水线时已经核对过，但白名单可能在那之后改过。
        if (!properties.getDeploy().isInstanceAllowed(config.getInstanceId())) {
            throw new VolcanoException(
                HttpStatus.BAD_REQUEST,
                VolcanoErrorCodes.INSTANCE_NOT_ALLOWED,
                "Instance is not in firefly.volcano.deploy.allowed-instance-ids: "
                    + config.getInstanceId());
        }

        Long pipelineBuildId = build.getPipelineBuildId();
        SelectedArtifact artifact =
            artifactDeliveryService
                .findSelectedArtifact(pipelineBuildId)
                .orElseThrow(
                    () ->
                        new VolcanoException(
                            HttpStatus.INTERNAL_SERVER_ERROR,
                            VolcanoErrorCodes.ARTIFACT_MISSING,
                            "Pipeline build has no selected artifact: " + pipelineBuildId));
        ArtifactDownload download = artifactDeliveryService.prepareDownload(pipelineBuildId);

        String releaseId = RELEASE_TIME.format(clock.instant()) + "-" + build.getId();
        BootstrapInput input = bootstrapInput(record, artifact, download, releaseId);
        RunCommandSpec spec =
            new RunCommandSpec(
                config.getInstanceId(),
                "firefly-" + UUID.randomUUID().toString().replace("-", ""),
                description(record),
                bootstrapRenderer.render(input).content(),
                config.getRunAs(),
                Math.toIntExact(input.timeoutSeconds()));
        return new DeployCommand(spec, releaseId);
    }

    /**
     * 命令的超时。max-timeout 在流水线创建之后被调小时，以现在的为准，这样一次部署占用处理名额的
     * 上限对所有流水线都成立。
     */
    Duration timeout(VolcanoDeployConfigEntity config) {
        Duration configured = Duration.ofSeconds(config.getTimeoutSeconds());
        Duration max = properties.getDeploy().getMaxTimeout();
        return configured.compareTo(max) > 0 ? max : configured;
    }

    private BootstrapInput bootstrapInput(
        DeployRecord record,
        SelectedArtifact artifact,
        ArtifactDownload download,
        String releaseId) {
        String extension = artifact.extension();
        boolean noExtension = extension.isEmpty();
        return BootstrapInput.builder()
            .appName(record.config().getAppName())
            .rootDir(properties.getDeploy().getRootDir())
            .releaseId(releaseId)
            .handling(ArtifactHandling.ofExtension(extension))
            // 文件名不带版本号，current 下面的路径因此不随版本变化。
            .targetName(artifact.uploadName() + (noExtension ? "" : "." + extension))
            // 没有扩展名的是 GOLANG 制品库里的二进制。
            .executable(noExtension)
            .sizeBytes(artifact.sizeBytes())
            .sha256(artifact.sha256())
            .artifactName(artifact.artifactName())
            .artifactVersion(artifact.version())
            .downloadUrl(download.url())
            .downloadHeaders(download.headers())
            .deployScript(record.config().getDeployScript())
            .timeoutSeconds(timeout(record.config()).toSeconds())
            .keepReleases(properties.getDeploy().getKeepReleases())
            .pipelineBuildId(record.build().getPipelineBuildId())
            .build();
    }

    /** 在云助手的控制台里看到的说明。 */
    private static String description(DeployRecord record) {
        VolcanoDeployBuildEntity build = record.build();
        return "Firefly deploy: pipelineBuild="
            + build.getPipelineBuildId()
            + " jobBuild="
            + build.getJobBuildId()
            + " attempt="
            + build.getExecutionAttempt()
            + " app="
            + record.config().getAppName();
    }
}
