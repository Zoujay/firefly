package firefly.github.model;

public enum GitHubSubscriptionStatus {
    PROVISIONING,
    ACTIVE,
    DELETING,
    DELETED,
    ERROR,
    ORPHANED;

    /**
     * DELETED 和 ORPHANED 状态的订阅不再接收事件。
     * 再次订阅同一个仓库时，会在原来那一行上重新创建订阅。
     */
    public boolean isRetired() {
        return this == DELETED || this == ORPHANED;
    }
}
