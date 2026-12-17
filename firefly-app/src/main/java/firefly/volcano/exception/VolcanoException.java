package firefly.volcano.exception;

import org.springframework.http.HttpStatusCode;

/**
 * 与部署有关的业务错误：HTTP 状态码、错误码和一条不含敏感信息的消息。
 *
 * <p>执行部署时也用它表示命令渲染不出来，这时错误码和消息记进部署记录，状态码用不上。
 */
public class VolcanoException extends RuntimeException {

    private final HttpStatusCode status;
    private final String code;

    public VolcanoException(HttpStatusCode status, String code, String message) {
        super(message);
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
