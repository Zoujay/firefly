package firefly.artifact.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.Map;

/**
 * 制品库服务"下载地址"接口的响应。
 *
 * <p>预签名地址只用来渲染部署命令，不写日志、数据库和 Kafka，也不出现在流水线服务自己的接口
 * 响应里；toString() 因此不输出它。
 *
 * @param headers 下载时必须带上的请求头；地址里绑定了 VersionId 时为空
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DownloadUrlResult(String url, Instant expiresAt, Map<String, String> headers) {

    @Override
    public String toString() {
        return "DownloadUrlResult[url=<redacted>, expiresAt="
            + expiresAt
            + ", headers="
            + (headers == null ? "[]" : headers.keySet())
            + "]";
    }
}
