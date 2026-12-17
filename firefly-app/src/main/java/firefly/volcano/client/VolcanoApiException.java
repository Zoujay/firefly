package firefly.volcano.client;

/**
 * 调用火山 OpenAPI 失败。
 *
 * <p>消息里有火山的错误码、消息和 RequestId，已经去掉了 AK/SK 和地址里的查询串，可以写进日志和
 * 数据库。SDK 抛出的原始异常不作为 cause 带上：它的 toString() 会输出整个响应体，其中可能有命令
 * 正文。
 */
public class VolcanoApiException extends RuntimeException {

    /** 调用失败之后，请求有没有被执行。 */
    public enum Kind {
        /** 请求被明确拒绝，没有执行；再试多半也不会成功。 */
        REJECTED,
        /** 请求被限流，没有执行；稍后再试可能成功。 */
        THROTTLED,
        /** 不知道请求有没有被执行：网络错误、超时、5xx，以及看不懂的响应。 */
        UNKNOWN
    }

    private final Kind kind;
    private final int httpStatus;
    private final String providerCode;
    private final String providerMessage;
    private final String requestId;

    /**
     * @param operation 火山接口的名字，例如 RunCommand
     * @param httpStatus 没有收到响应时是 0
     * @param providerCode 火山的错误码；响应里没有时是空字符串
     * @param providerMessage 火山的错误消息，没有时是空字符串；必须已经脱敏
     * @param requestId 没有时是空字符串
     * @param reason 没有火山的错误码时，说明发生了什么；必须不含敏感信息
     */
    public VolcanoApiException(
        String operation,
        Kind kind,
        int httpStatus,
        String providerCode,
        String providerMessage,
        String requestId,
        String reason) {
        super(
            describe(
                operation, kind, httpStatus, providerCode, providerMessage, requestId, reason));
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.providerCode = providerCode;
        this.providerMessage = providerMessage;
        this.requestId = requestId;
    }

    public Kind getKind() {
        return kind;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getProviderCode() {
        return providerCode;
    }

    public String getProviderMessage() {
        return providerMessage;
    }

    public String getRequestId() {
        return requestId;
    }

    private static String describe(
        String operation,
        Kind kind,
        int httpStatus,
        String providerCode,
        String providerMessage,
        String requestId,
        String reason) {
        StringBuilder text = new StringBuilder(operation).append(" failed: ").append(kind);
        if (httpStatus > 0) {
            text.append(", http=").append(httpStatus);
        }
        if (!providerCode.isEmpty()) {
            text.append(", code=").append(providerCode);
        }
        if (!providerMessage.isEmpty()) {
            text.append(", message=").append(providerMessage);
        }
        if (!requestId.isEmpty()) {
            text.append(", requestId=").append(requestId);
        }
        if (!reason.isEmpty()) {
            text.append(", reason=").append(reason);
        }
        return text.toString();
    }
}
