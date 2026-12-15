package firefly.artifact.dto;

/**
 * 向制品库服务取下载地址的请求：带上制品快照里的 SHA-256 和大小，让制品库服务判断制品在触发
 * 之后有没有被覆盖。
 */
public record DownloadUrlRequest(String sha256, long sizeBytes) {

}
