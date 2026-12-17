package firefly.volcano.client;

import java.util.Optional;

/**
 * 部署用到的火山 ECS 云助手接口。
 *
 * <p>每个方法都是一次远程调用，调用时线程上不能有数据库事务。调用失败时只抛出
 * {@link VolcanoApiException}，由它的 kind 说明请求有没有被执行。
 */
public interface VolcanoEcsClient {

    /** 查询云助手 Agent 的状态；返回结果里没有这台实例时为空。 */
    Optional<CloudAssistantStatus> describeCloudAssistantStatus(String instanceId);

    /**
     * 发送一次命令。
     *
     * <p>RunCommand 没有幂等参数，重复调用就是重复执行，所以实现不得重试：一次调用最多发出一个
     * 请求。
     */
    DispatchedCommand runCommand(RunCommandSpec spec);

    /** 按作业名称查找执行记录，名称必须完全相同；没有时为空。 */
    Optional<String> findInvocationIdByName(String invocationName);

    /** 查询命令在这台实例上的执行结果；还没有结果记录时为空。 */
    Optional<InvocationResult> describeInvocationResult(String invocationId, String instanceId);
}
