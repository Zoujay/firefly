package firefly.artifact.dto;

import firefly.artifact.model.ArtifactRepositoryEntity;

import java.time.Instant;
import java.time.ZoneOffset;

/**
 * 制品库。新建和查询返回同样的结构。
 *
 * @param id 制品库的 public_id
 */
public record RepositoryResponse(
    String id,
    String name,
    String type,
    String description,
    String storageType,
    String bucket,
    String status,
    Instant createdAt) {

    public static RepositoryResponse from(ArtifactRepositoryEntity repository) {
        return new RepositoryResponse(
            repository.getPublicId(),
            repository.getRepositoryName(),
            repository.getRepositoryType().name(),
            repository.getDescription(),
            repository.getStorageType(),
            repository.getBucketName(),
            repository.getStatus(),
            repository.getCreatedAt().toInstant(ZoneOffset.UTC));
    }
}
