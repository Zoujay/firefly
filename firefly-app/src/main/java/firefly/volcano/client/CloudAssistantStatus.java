package firefly.volcano.client;

/** 一台实例上云助手 Agent 的状态。status 为 Running 时才能接收命令。 */
public record CloudAssistantStatus(
    String instanceId,
    String osType,
    String status,
    String clientVersion,
    String lastHeartbeatTime) {

}
