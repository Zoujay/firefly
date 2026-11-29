package firefly.github.model;

public enum GitHubSubscriptionStatus {
    PROVISIONING,
    ACTIVE,
    DELETING,
    DELETED,
    ERROR,
    ORPHANED;

    /**
     * DELETED and ORPHANED subscriptions no longer accept events. Subscribing the same repository
     * again recreates them on their existing row.
     */
    public boolean isRetired() {
        return this == DELETED || this == ORPHANED;
    }
}
