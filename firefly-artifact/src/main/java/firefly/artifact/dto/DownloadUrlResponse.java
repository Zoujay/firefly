package firefly.artifact.dto;

import java.time.Instant;
import java.util.Map;

/**
 * 预签名下载地址。
 *
 * <p>地址只出现在这一次响应里，制品库服务不保存它，也不写进日志；toString() 因此不输出它。
 *
 * @param headers 下载时必须带上的请求头；地址里绑定了 VersionId 时为空
 */
public record DownloadUrlResponse(String url, Instant expiresAt, Map<String, String> headers) {

    @Override
    public String toString() {
        return "DownloadUrlResponse[url=<redacted>, expiresAt="
            + expiresAt
            + ", headers="
            + headers.keySet()
            + "]";
    }
}
