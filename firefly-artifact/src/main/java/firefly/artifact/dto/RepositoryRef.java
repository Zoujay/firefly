package firefly.artifact.dto;

import firefly.artifact.model.ArtifactRepositoryEntity;

/**
 * 供流水线服务调用的接口里附带的制品库信息。
 *
 * @param id 制品库的 public_id
 */
public record RepositoryRef(String id, String name, String type) {

    public static RepositoryRef from(ArtifactRepositoryEntity repository) {
        return new RepositoryRef(
            repository.getPublicId(),
            repository.getRepositoryName(),
            repository.getRepositoryType().name());
    }
}
