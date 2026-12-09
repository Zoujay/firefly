package firefly.artifact.storage;

import java.util.Map;

/**
 * 预签名下载地址，以及下载时必须带上的请求头。
 *
 * <p>地址本身就是下载凭证，所以 toString() 不输出它。
 */
public record PresignedDownload(String url, Map<String, String> headers) {

    public PresignedDownload {
        headers = Map.copyOf(headers);
    }

    @Override
    public String toString() {
        return "PresignedDownload[url=<redacted>, headers=" + headers.keySet() + "]";
    }
}
