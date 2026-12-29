package firefly.query.dto;

import firefly.artifact.model.ArtifactTriggerConfigEntity;

/**
 * ARTIFACT 流水线的触发源：创建时选定的制品库，以及上传名限定。
 *
 * @param repositoryId 制品库服务里制品库的 public_id
 * @param uploadName 限定的上传名；空字符串表示不限定
 */
public record ArtifactOriginInfo(String repositoryId, String uploadName) {

    public static ArtifactOriginInfo from(ArtifactTriggerConfigEntity config) {
        return new ArtifactOriginInfo(config.getRepositoryId(), config.getUploadName());
    }
}
