package firefly.query.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/** 查询接口的业务错误：HTTP 状态码、错误码和一条不含敏感信息的消息。 */
public class PipelineQueryException extends RuntimeException {

    private final HttpStatusCode status;
    private final String code;

    public PipelineQueryException(HttpStatusCode status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static PipelineQueryException pipelineNotFound(Long pipelineId) {
        return new PipelineQueryException(
            HttpStatus.NOT_FOUND,
            PipelineQueryErrorCodes.PIPELINE_NOT_FOUND,
            "Pipeline was not found: " + pipelineId);
    }

    public static PipelineQueryException pipelineBuildNotFound(Long pipelineBuildId) {
        return new PipelineQueryException(
            HttpStatus.NOT_FOUND,
            PipelineQueryErrorCodes.PIPELINE_BUILD_NOT_FOUND,
            "Pipeline build was not found: " + pipelineBuildId);
    }

    public HttpStatusCode getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
