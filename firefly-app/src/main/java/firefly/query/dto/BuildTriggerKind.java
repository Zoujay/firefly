package firefly.query.dto;

/** 一次执行是怎样发起的。 */
public enum BuildTriggerKind {
    /** 手动执行：ARTIFACT 和 VOLCANO 的执行都是，GitHub 流水线的手动执行也是。 */
    MANUAL,
    /** GitHub Webhook 触发的执行。 */
    WEBHOOK
}
