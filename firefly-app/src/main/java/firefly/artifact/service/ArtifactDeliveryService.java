package firefly.artifact.service;

import java.util.Optional;

/**
 * 部署插件取得制品的唯一入口。
 *
 * <p>pipelineBuildID 在建单时就写进了部署记录，插件运行时从那里取得，不需要再从 jobBuildID 反查。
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
