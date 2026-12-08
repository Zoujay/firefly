package firefly.artifact.service;

import java.io.IOException;
import java.io.InputStream;

/**
 * 一次上传请求。
 *
 * @param repositoryId 制品库的 public_id
 * @param version 路径里的版本号
 * @param fileName 路径里的文件名，只用来得出上传名和扩展名
 * @param contentLength Content-Length 请求头的值；请求没有带时为 null
 * @param expectedSha256 X-Firefly-Sha256 请求头的值；请求没有带时为 null
 * @param body 请求体。校验通过之后才会打开，这样被拒绝的上传不会读取请求体
 */
public record UploadRequest(
    String repositoryId,
    String version,
    String fileName,
    Long contentLength,
    String expectedSha256,
    BodySource body) {

    /** 需要时才打开的请求体。 */
    @FunctionalInterface
    public interface BodySource {

        InputStream open() throws IOException;
    }
}
