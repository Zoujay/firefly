package firefly.artifact.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 取下载地址的请求：流水线服务把制品快照里的 SHA-256 和大小带过来，用来判断制品在触发之后有没有
 * 被覆盖。
 */
public record DownloadUrlRequest(@NotBlank String sha256, @NotNull Long sizeBytes) {

}
