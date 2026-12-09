package firefly.artifact.service;

import java.util.Optional;

/**
 * 部署插件取得制品的唯一入口。
 *
 * <p>插件运行时拿到的是 jobBuildID，按 job_build → stage_build → pipeline_build 取得
 * pipelineBuildID 之后再调用这里。
 */
public interface ArtifactDeliveryService {

    /** 本次构建所选制品的快照；构建不是由制品库触发时返回空。 */
    Optional<SelectedArtifact> findSelectedArtifact(Long pipelineBuildID);

    /**
     * 向制品库服务取本次所选制品的下载地址：只允许 GET 这一个对象，短期有效。
     * 这是一次远程调用，必须在事务之外调用。
     *
     * <p>制品库服务返回错误时（例如所选的 SNAPSHOT 已经被覆盖：ARTIFACT_OVERWRITTEN），抛出
     * 带同一个错误码的 ArtifactException，部署 Job 以它作为失败原因。
     *
     * @throws IllegalStateException 这次构建不是由制品库触发的
     */
    ArtifactDownload prepareDownload(Long pipelineBuildID);
}
