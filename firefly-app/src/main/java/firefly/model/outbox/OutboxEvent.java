package firefly.model.outbox;

import static firefly.constant.PersistenceDefaults.UNSET_TIME;

import firefly.constant.OutboxStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import lombok.Getter;

import org.apache.commons.lang3.StringUtils;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

/**
 * Firefly 准备发布的 Kafka 消息的持久化记录。
 *
 * <p>Outbox 用来弥合修改 MySQL 状态与发送 Kafka 之间的缺口：业务变更和这一行在同一个数据库
 * 事务中提交。Kafka 发布只在这次提交之后进行。因此，崩溃或发送失败会留下一条明确的
 * PENDING/PUBLISHING/FAILED 行供人工恢复，而不是悄无声息地丢掉下游事件。
 */
@Getter
@Entity
@Table(
    name = "outbox_event",
    uniqueConstraints =
    @UniqueConstraint(name = "uidx_outbox_message_uuid", columnNames = "message_uuid"),
    indexes =
    @Index(
        name = "idx_outbox_publish_status",
        columnList = "publish_status,created_at,id"))
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /**
     * 稳定的业务幂等键。数字 ID 只是数据库层面的标识；重复的逻辑事件仍靠这个 UUID 拒绝。
     */
    @Column(name = "message_uuid", nullable = false, updatable = false, length = 36)
    private String messageUUID = StringUtils.EMPTY;

    @Column(name = "topic", nullable = false, updatable = false, length = 249)
    private String topic = StringUtils.EMPTY;

    @Column(name = "message_key", nullable = false, updatable = false, length = 128)
    private String messageKey = StringUtils.EMPTY;

    @Column(name = "message_type", nullable = false, updatable = false, length = 128)
    private String messageType = StringUtils.EMPTY;

    @Lob
    @Column(name = "payload", nullable = false, updatable = false)
    private String payload = StringUtils.EMPTY;

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_status", nullable = false, length = 32)
    private OutboxStatus publishStatus = OutboxStatus.PENDING;

    @Column(name = "publish_attempt", nullable = false)
    private Integer publishAttempt = 0;

    @Column(name = "publisher_id", nullable = false, length = 128)
    private String publisherID = StringUtils.EMPTY;

    @Column(name = "publishing_started_at", nullable = false)
    private LocalDateTime publishingStartedAt = UNSET_TIME;

    @Column(name = "publishing_finished_at", nullable = false)
    private LocalDateTime publishingFinishedAt = UNSET_TIME;

    @Column(name = "last_error", nullable = false, length = 2048)
    private String lastError = StringUtils.EMPTY;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
