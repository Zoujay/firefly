package firefly.service.pluginbuild;

import firefly.constant.PluginType;

/**
 * One plugin run that a Job RUNNING message has started and committed.
 *
 * <p>It is handed from the message transaction to {@link PluginExecutor}, which runs the plugin
 * after that transaction has committed and its connection has gone back to the pool. It carries
 * only identifiers, so holding it does not keep any JPA entity or database resource alive.
 */
public record PluginExecution(
    PluginType pluginType, Long pluginBuildID, Long jobBuildID, Integer executionAttempt) {

}
