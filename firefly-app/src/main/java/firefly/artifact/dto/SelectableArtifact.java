package firefly.artifact.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/** 可选制品列表里的一项，字段与制品库服务的制品列表相同。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SelectableArtifact(
    String artifactName,
    String uploadName,
    String version,
    boolean snapshot,
    long sizeBytes,
    String sha256,
    Instant uploadedAt,
    String uploadedBy) {

}
