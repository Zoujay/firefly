package firefly.service.pluginbuild;

import firefly.constant.PluginType;

/**
 * 由 Job RUNNING 消息启动并已提交的一次 Plugin 运行。
 *
 * <p>它由消息事务交给 {@link PluginExecutor}，后者在该事务提交、连接归还连接池之后运行 Plugin。
 * 它只携带标识符，因此持有它不会让任何 JPA 实体或数据库资源保持存活。
 */
public record PluginExecution(
    PluginType pluginType, Long pluginBuildID, Long jobBuildID, Integer executionAttempt) {

}
