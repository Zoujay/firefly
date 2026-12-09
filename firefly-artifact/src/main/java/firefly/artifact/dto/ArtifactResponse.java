package firefly.artifact.dto;

import firefly.artifact.model.ArtifactEntity;

import java.time.Instant;
import java.time.ZoneOffset;

/** 制品列表和制品详情里的一个制品。不包含 Bucket、对象 Key、ETag 和任何凭据信息。 */
public record ArtifactResponse(
    String artifactName,
    String uploadName,
    String version,
    boolean snapshot,
    long sizeBytes,
    String sha256,
    Instant uploadedAt,
    String uploadedBy) {

    public static ArtifactResponse from(ArtifactEntity artifact) {
        return new ArtifactResponse(
            artifact.getArtifactName(),
            artifact.getUploadName(),
            artifact.getVersion(),
            artifact.isSnapshot(),
            artifact.getSizeBytes(),
            artifact.getSha256(),
            artifact.getUploadedAt().toInstant(ZoneOffset.UTC),
            artifact.getUploadedBy());
    }
}
