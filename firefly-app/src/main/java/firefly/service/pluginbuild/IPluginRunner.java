package firefly.service.pluginbuild;

import firefly.constant.BuildStatus;
import firefly.constant.PluginType;

/**
 * 完成 Plugin 的实际工作，也就是可能耗时数秒乃至数分钟的那一部分。
 *
 * <p>{@link #run} 由 {@link PluginExecutor} 在 Job RUNNING 消息事务提交之后调用，所在线程上
 * 既没有绑定事务，也没有绑定池化的 JDBC 连接。请保持这一点：
 *
 * <ul>
 *   <li>不要给实现类加 {@code @Transactional}。包住整个运行过程的事务会在开始时从连接池取出
 *       一个连接，一直占用到 Plugin 结束，而这正是这次拆分要防止的情况。
 *   <li>运行所需的一切都应在开始前加载好，或通过各自独立提交的短调用读取。绝不要让事务在长时间
 *       等待期间保持打开。
 * </ul>
 *
 * <p>数据库中的状态记录（RUNNING 标记、结果消息）仍放在 {@link IPluginBuild} 中，在运行前后的
 * 短事务里完成。
 */
public interface IPluginRunner {

    PluginType getPluginType();

    /**
     * 运行 Plugin，并报告它以何种状态结束。
     *
     * @return {@link BuildStatus#SUCCESS} 或 {@link BuildStatus#FAILURE}；返回其他任何值或抛出
     *     异常，都按 {@link BuildStatus#FAILURE} 记录
     */
    BuildStatus run(PluginExecution execution);
}
