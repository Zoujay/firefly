package firefly.constant;

/**
 * 存放在 Inbox 表中的入站 Kafka 消息的处理状态。
 *
 * <p>状态流转刻意设计得很明确：
 *
 * <ol>
 *   <li>Kafka 归档：新行从 ARCHIVED 开始。
 *   <li>原子领取：ARCHIVED（或经人工重试的 FAILURE）-> PROCESSING。
 *   <li>业务提交：PROCESSING -> SUCCESS，与业务状态变更和下游 Outbox 插入在同一个事务中完成。
 *   <li>业务回滚：在新事务中 PROCESSING -> FAILURE；被遗弃的 PROCESSING 行也可以由管理员
 *       重置为 FAILURE。
 * </ol>
 *
 * <p>SUCCESS 是终态。FAILURE 只能通过管理员的操作回到 PROCESSING；
 * 没有数据库轮询器，也没有自动重试。
 */
public enum MessageProcessingStatus {
    ARCHIVED,

    PROCESSING,

    SUCCESS,

    FAILURE
}
