package firefly.artifact.exception;

import org.springframework.http.HttpStatusCode;

/**
 * 与制品有关的业务错误：HTTP 状态码、错误码和一条不含敏感信息的消息。
 *
 * <p>制品库服务返回的错误会原样变成这个异常（状态码、错误码和消息都不变），所以状态码用的是
 * HttpStatusCode，而不是只能表示标准状态码的枚举。
 */
public class ArtifactException extends RuntimeException {

    private final HttpStatusCode status;
    private final String code;

    public ArtifactException(HttpStatusCode status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public ArtifactException(
        HttpStatusCode status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public HttpStatusCode getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
