package firefly.volcano.client;

/**
 * RunCommand 已经接受的一条命令。
 *
 * @param requestId 这次调用的 RequestId，向火山提交工单时用得上；响应里没有时为空字符串
 */
public record DispatchedCommand(String invocationId, String requestId) {

}
