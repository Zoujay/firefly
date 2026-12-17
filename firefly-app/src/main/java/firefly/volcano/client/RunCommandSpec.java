package firefly.volcano.client;

/**
 * 一次 RunCommand 的参数。
 *
 * @param invocationName 作业名称，由 Firefly 保证唯一；不确定命令是否发出时按它查找
 * @param commandContent 已经 Base64 编码的命令正文。里面有部署脚本和预签名地址，所以 toString()
 *     不输出它
 */
public record RunCommandSpec(
    String instanceId,
    String invocationName,
    String invocationDescription,
    String commandContent,
    String username,
    int timeoutSeconds) {

    @Override
    public String toString() {
        return "RunCommandSpec[instanceId="
            + instanceId
            + ", invocationName="
            + invocationName
            + ", username="
            + username
            + ", timeoutSeconds="
            + timeoutSeconds
            + ", commandContent=<redacted>]";
    }
}
