package firefly.constant;

/**
 * 出站 Kafka 事件的发布状态。
 *
 * <p>状态流转刻意设计得很明确：
 *
 * <ol>
 *   <li>业务事务：新行从 PENDING 开始。
 *   <li>原子发布领取：PENDING（或经人工重试的 FAILED）-> PUBLISHING。
 *   <li>Kafka 确认：PUBLISHING -> SENT。
 *   <li>发送异常：PUBLISHING -> FAILED。崩溃可能让行停在 PUBLISHING，管理员只有在核实
 *       之后才会把它重置为 FAILED。
 * </ol>
 *
 * <p>SENT 是终态。PENDING/FAILED 的恢复由管理员触发；没有后台轮询器会重试事件。
 */
public enum OutboxStatus {
    PENDING,

    PUBLISHING,

    SENT,

    FAILED
}
