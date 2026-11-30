package firefly.service.pluginbuild;

import firefly.constant.BuildStatus;
import firefly.constant.PluginType;

/**
 * Does the actual work of a plugin: the part that may take seconds or minutes.
 *
 * <p>{@link #run} is called by {@link PluginExecutor} after the Job RUNNING message transaction has
 * committed, on a thread with no transaction and no pooled JDBC connection bound to it. Keep it that
 * way:
 *
 * <ul>
 *   <li>Do not annotate implementations with {@code @Transactional}. A transaction around the run
 *       would take a connection from the pool when it begins and keep it until the plugin finishes,
 *       which is exactly what this split exists to prevent.
 *   <li>Everything the run needs should be loaded before it starts, or read through short calls
 *       that commit on their own. Never keep a transaction open across a long wait.
 * </ul>
 *
 * <p>Bookkeeping in the database (RUNNING marker, result message) stays in {@link IPluginBuild},
 * inside the short transactions that surround the run.
 */
public interface IPluginRunner {

    PluginType getPluginType();

    /**
     * Runs the plugin and reports how it ended.
     *
     * @return {@link BuildStatus#SUCCESS} or {@link BuildStatus#FAILURE}; any other value, or an
     *     exception, is recorded as {@link BuildStatus#FAILURE}
     */
    BuildStatus run(PluginExecution execution);
}
