package firefly.artifact.exception;

import org.springframework.http.HttpStatus;

/** 制品库服务的业务错误：HTTP 状态码、错误码和一条不含敏感信息的消息。 */
public class ArtifactException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ArtifactException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public ArtifactException(HttpStatus status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
