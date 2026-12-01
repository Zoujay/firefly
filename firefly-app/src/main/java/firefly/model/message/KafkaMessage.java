package firefly.model.message;

import static firefly.constant.PersistenceDefaults.UNSET_TIME;

import firefly.constant.MessageProcessingStatus;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.MappedSuperclass;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import org.apache.commons.lang3.StringUtils;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Firefly 收到的 Kafka 消息的通用 Inbox 记录。
 *
 * <p>四张具体的 Inbox 表会在 offset 被确认之前持久化原始 Kafka 记录。除了按业务 UUID 去重，
 * Inbox 还记录业务处理是已归档、处理中、已成功，还是失败后等待人工恢复。
 */
@Getter
@MappedSuperclass
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public abstract class KafkaMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "message_uuid", nullable = false, updatable = false, length = 36)
    private String messageUUID;

    @Column(name = "topic", nullable = false, updatable = false, length = 249)
    private String topic;

    @Column(name = "kafka_partition", nullable = false, updatable = false)
    private Integer kafkaPartition;

    @Column(name = "kafka_offset", nullable = false, updatable = false)
    private Long kafkaOffset;

    @Column(name = "message_key", nullable = false, updatable = false, length = 512)
    private String messageKey = StringUtils.EMPTY;

    @Lob
    @Column(name = "payload", nullable = false, updatable = false)
    private String payload = StringUtils.EMPTY;

    @CreationTimestamp
    @Column(name = "received_at", nullable = false, updatable = false)
    private LocalDateTime receivedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", nullable = false, length = 32)
    private MessageProcessingStatus processingStatus = MessageProcessingStatus.ARCHIVED;

    @Column(name = "processing_attempt", nullable = false)
    private Integer processingAttempt = 0;

    @Column(name = "processor_id", nullable = false, length = 128)
    private String processorID = StringUtils.EMPTY;

    @Column(name = "processing_started_at", nullable = false)
    private LocalDateTime processingStartedAt = UNSET_TIME;

    @Column(name = "processing_finished_at", nullable = false)
    private LocalDateTime processingFinishedAt = UNSET_TIME;

    @Column(name = "last_error", nullable = false, length = 2048)
    private String lastError = StringUtils.EMPTY;

    protected KafkaMessage(
        String messageUUID,
        String topic,
        Integer kafkaPartition,
        Long kafkaOffset,
        String messageKey,
        String payload) {
        this.messageUUID = messageUUID;
        this.topic = topic;
        this.kafkaPartition = kafkaPartition;
        this.kafkaOffset = kafkaOffset;
        this.messageKey = messageKey == null ? StringUtils.EMPTY : messageKey;
        this.payload = Objects.requireNonNull(payload, "payload must not be null");
    }
}
