package firefly.artifact.dto;

import java.time.Instant;

/** 错误响应：只有错误码和脱敏消息，不含凭据、对象 Key 和预签名地址。 */
public record ArtifactErrorResponse(String code, String message, Instant timestamp) {

}
