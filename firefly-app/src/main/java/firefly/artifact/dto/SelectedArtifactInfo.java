package firefly.artifact.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * 制品库服务"所选制品"接口的响应：这个制品此刻的信息。流水线服务把它存成本次构建的制品快照。
 *
 * <p>snapshot 和 sizeBytes 用的是包装类型：响应里缺了字段时得到的是 null，可以被发现，而不是悄悄
 * 变成 false 和 0 再写进快照。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SelectedArtifactInfo(
    ArtifactRepositoryRef repository,
    String artifactName,
    String uploadName,
    String version,
    String extension,
    Boolean snapshot,
    Long sizeBytes,
    String sha256,
    Instant uploadedAt) {

}
