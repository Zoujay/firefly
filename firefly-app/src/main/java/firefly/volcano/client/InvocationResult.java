package firefly.volcano.client;

/**
 * 一条命令在一台实例上的执行结果，字段是火山返回的原始值。
 *
 * @param status 还没有结束时是 Pending 或 Running，结束后是 Success、Failed 或 Timeout
 * @param exitCode 没有给出时为 null
 * @param output Base64 编码的命令输出。保存之前要先脱敏，所以 toString() 不输出它
 */
public record InvocationResult(
    String status,
    Integer exitCode,
    String errorCode,
    String errorMessage,
    String output,
    String startTime,
    String endTime) {

    @Override
    public String toString() {
        return "InvocationResult[status="
            + status
            + ", exitCode="
            + exitCode
            + ", errorCode="
            + errorCode
            + ", startTime="
            + startTime
            + ", endTime="
            + endTime
            + "]";
    }
}
