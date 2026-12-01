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
 * 在任何事务之外运行一个已启动的 Plugin。
 *
 * <p>这个 bean 有意不做成事务性的。调用方必须先提交消息事务，这样无论 Plugin 运行多久，都既不
 * 占用池化连接，也不持有启动 Job 时加上的行锁。一旦出现回归，下面的检查会让它立即报错，而不是
 * 让连接池慢慢被耗尽。
 *
 * <p>Plugin 抛出异常或返回非终态状态，都算作构建失败，这个失败随后沿正常的
 * Plugin -> Job -> Stage -> Pipeline 路径传递。基础设施问题（例如缺少 runner，或在事务内部
 * 调用）则直接抛出异常，让 Inbox 消息失败，待原因修复后再重试。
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
