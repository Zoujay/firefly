package firefly.artifact.dto;

import firefly.artifact.model.ArtifactEntity;

import java.time.Instant;
import java.time.ZoneOffset;

/**
 * 上传的结果。新建制品和覆盖 SNAPSHOT 返回同样的结构。
 *
 * @param overwritten 这次上传是否覆盖了一个已有的 SNAPSHOT
 */
public record UploadResponse(
    String artifactName,
    String uploadName,
    String version,
    boolean snapshot,
    boolean overwritten,
    long sizeBytes,
    String sha256,
    Instant uploadedAt) {

    public static UploadResponse from(ArtifactEntity artifact, boolean overwritten) {
        return new UploadResponse(
            artifact.getArtifactName(),
            artifact.getUploadName(),
            artifact.getVersion(),
            artifact.isSnapshot(),
            overwritten,
            artifact.getSizeBytes(),
            artifact.getSha256(),
            artifact.getUploadedAt().toInstant(ZoneOffset.UTC));
    }
}
