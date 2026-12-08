package firefly.artifact.service;

import java.time.Instant;
import java.util.Map;

/**
 * 一次部署用的下载信息：预签名地址只允许 GET 所选制品这一个对象，短期有效。
 *
 * <p>地址只用来渲染部署命令，不能写进日志、数据库和 Kafka，也不能出现在任何接口响应里；
 * toString() 因此不输出它。虚拟机下载之后仍要按 sizeBytes 和 sha256 校验内容。
 *
 * @param expiresAt 地址的过期时间
 * @param headers 下载时必须带上的请求头（例如 If-Match）；不需要时为空
 */
public record ArtifactDownload(
    String url,
    Instant expiresAt,
    Map<String, String> headers,
    String artifactName,
    long sizeBytes,
    String sha256) {

    public ArtifactDownload {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    @Override
    public String toString() {
        return "ArtifactDownload[url=<redacted>, expiresAt="
            + expiresAt
            + ", headers="
            + headers.keySet()
            + ", artifactName="
            + artifactName
            + ", sizeBytes="
            + sizeBytes
            + ", sha256="
            + sha256
            + "]";
    }
}
