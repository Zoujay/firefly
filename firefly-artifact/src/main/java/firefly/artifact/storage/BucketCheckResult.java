package firefly.artifact.storage;

/** 检查 Bucket 的结果。检查本身失败（凭据无效、没有权限、网络错误）不在这里，而是抛出异常。 */
public enum BucketCheckResult {

    /** Bucket 存在，并且在配置的 Region 里。 */
    OK,

    NOT_FOUND,

    /** Bucket 存在，但不在配置的 Region 里。 */
    REGION_MISMATCH
}
