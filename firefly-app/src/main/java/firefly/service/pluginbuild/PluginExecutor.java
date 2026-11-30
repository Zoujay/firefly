package firefly.service.pluginbuild;

import firefly.constant.BuildStatus;
import firefly.constant.PluginType;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Runs a started plugin outside of any transaction.
 *
 * <p>This bean is deliberately not transactional. The caller must have committed the message
 * transaction first, so that the plugin, however long it takes, holds neither a pooled connection
 * nor the row locks taken while starting the Job. The guard below turns a regression into an
 * immediate error instead of a connection pool that slowly runs dry.
 *
 * <p>A plugin that throws or returns a non-terminal status counts as a failed build. That failure
 * then travels the normal Plugin -> Job -> Stage -> Pipeline path. Infrastructure problems, such as
 * a missing runner or a call made inside a transaction, are thrown instead so that the Inbox message
 * fails and can be retried after the cause is fixed.
 */
@Slf4j
@Component
public class PluginExecutor {

    private final Map<PluginType, IPluginRunner> runners = new EnumMap<>(PluginType.class);

    public PluginExecutor(List<IPluginRunner> pluginRunners) {
        for (IPluginRunner runner : pluginRunners) {
            IPluginRunner previous = runners.put(runner.getPluginType(), runner);
            if (previous != null) {
                throw new IllegalStateException(
                    "More than one plugin runner for " + runner.getPluginType());
            }
        }
    }

    public BuildStatus execute(PluginExecution execution) {
        requireNoTransactionalResources(execution);
        IPluginRunner runner = runners.get(execution.pluginType());
        if (runner == null) {
            throw new IllegalStateException(
                "No plugin runner for plugin type: " + execution.pluginType());
        }

        BuildStatus result;
        try {
            result = runner.run(execution);
        } catch (RuntimeException exception) {
            log.error(
                "Plugin run failed: pluginType={}, pluginBuildID={}, executionAttempt={}",
                execution.pluginType(),
                execution.pluginBuildID(),
                execution.executionAttempt(),
                exception);
            return BuildStatus.FAILURE;
        }

        if (result != BuildStatus.SUCCESS && result != BuildStatus.FAILURE) {
            log.error(
                "Plugin run returned non-terminal status {}; recording FAILURE: pluginType={},"
                    + " pluginBuildID={}, executionAttempt={}",
                result,
                execution.pluginType(),
                execution.pluginBuildID(),
                execution.executionAttempt());
            return BuildStatus.FAILURE;
        }
        return result;
    }

    private static void requireNoTransactionalResources(PluginExecution execution) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || !TransactionSynchronizationManager.getResourceMap().isEmpty()) {
            throw new IllegalStateException(
                "Plugin must run after the message transaction commits, with no transaction or"
                    + " connection bound to the thread: pluginBuildID="
                    + execution.pluginBuildID());
        }
    }
}
