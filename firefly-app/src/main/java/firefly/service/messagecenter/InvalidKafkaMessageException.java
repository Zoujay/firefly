package firefly.service.messagecenter;

/**
 * 一条 Kafka 消息无法作为业务消息处理：不是合法 JSON、不是 JSON 对象，或缺少合法的 messageUUID。
 * 重试不会让它变得合法。
 */
public class InvalidKafkaMessageException extends IllegalArgumentException {

    private final String reason;

    InvalidKafkaMessageException(String description, String reason, Exception cause) {
        super(description, cause);
        this.reason = reason;
    }

    /** 不带 Kafka 位置的原因，例如 {@code messageUUID is missing}。 */
    public String getReason() {
        return reason;
    }
}
