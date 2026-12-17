package firefly.volcano.dto;

import java.time.Instant;

/** 错误响应：只有错误码和脱敏消息，不含 AK/SK、命令正文和预签名地址。 */
public record VolcanoErrorResponse(String code, String message, Instant timestamp) {

}
