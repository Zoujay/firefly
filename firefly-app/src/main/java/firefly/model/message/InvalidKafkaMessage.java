package firefly.model.message;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 一条无法写入 Inbox 的 Kafka 消息：不是合法 JSON、不是 JSON 对象，或缺少合法的 messageUUID。
 *
 * <p>这类消息重试多少次都不会变得合法，所以归档时会被单独跳过，不影响同一批里的其他消息。
 * 这里保留它在 Kafka 中的位置、原文和被跳过的原因，供人工排查。记录只会被插入，不会被修改。
 */
@Getter
@Entity
@Table(
    name = "invalid_kafka_message",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uidx_invalid_kafka_message_position",
            columnNames = {"topic", "kafka_partition", "kafka_offset"})
    },
    indexes = {
        @Index(name = "idx_invalid_kafka_message_received_at", columnList = "received_at,id")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InvalidKafkaMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "topic", nullable = false, updatable = false, length = 249)
    private String topic;

    @Column(name = "kafka_partition", nullable = false, updatable = false)
    private Integer kafkaPartition;

    @Column(name = "kafka_offset", nullable = false, updatable = false)
    private Long kafkaOffset;

    @Column(name = "message_key", nullable = false, updatable = false, length = 512)
    private String messageKey;

    @Lob
    @Column(name = "payload", nullable = false, updatable = false)
    private String payload;

    @Column(name = "reason", nullable = false, updatable = false, length = 2048)
    private String reason;

    @Column(name = "received_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime receivedAt;
}
