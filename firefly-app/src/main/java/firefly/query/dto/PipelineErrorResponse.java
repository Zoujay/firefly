package firefly.query.dto;

import java.time.Instant;

/** 查询接口的错误响应：只有错误码和消息，不含凭据和部署脚本。 */
public record PipelineErrorResponse(String code, String message, Instant timestamp) {

}
