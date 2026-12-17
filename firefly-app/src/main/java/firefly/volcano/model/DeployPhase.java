package firefly.volcano.model;

/**
 * 一次部署进行到哪一步。只有 VolcanoDeployRunner 写它，并且只向前走，声明的顺序就是前进的顺序。
 *
 * <p>它与部署记录上的框架状态（volcano_deploy_status）是两回事：框架状态由消息事务写入，Runner
 * 不碰。
 */
public enum DeployPhase {
    /** 还没有尝试发送命令。 */
    PENDING,
    /** 即将或者正在调用 RunCommand，或者调用之后不知道结果；invocation_name 已经写入。 */
    DISPATCHING,
    /** 命令已经发出，invocation_id 已经写入。 */
    INVOKED,
    /** 结论已定，写在 result 里。 */
    FINISHED
}
