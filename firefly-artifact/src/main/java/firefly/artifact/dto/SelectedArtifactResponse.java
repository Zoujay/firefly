package firefly.artifact.dto;

import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;

import java.time.Instant;
import java.time.ZoneOffset;

/** "所选制品"接口的响应：这个制品此刻的信息。流水线服务把它存成本次构建的制品快照。 */
public record SelectedArtifactResponse(
    RepositoryRef repository,
    String artifactName,
    String uploadName,
    String version,
    String extension,
    boolean snapshot,
    long sizeBytes,
    String sha256,
    Instant uploadedAt) {

    public static SelectedArtifactResponse from(
        ArtifactRepositoryEntity repository, ArtifactEntity artifact) {
        return new SelectedArtifactResponse(
            RepositoryRef.from(repository),
            artifact.getArtifactName(),
            artifact.getUploadName(),
            artifact.getVersion(),
            artifact.getExtension(),
            artifact.isSnapshot(),
            artifact.getSizeBytes(),
            artifact.getSha256(),
            artifact.getUploadedAt().toInstant(ZoneOffset.UTC));
    }
}
