package firefly.volcano.plugin;

/** 解析并校验之后的 pluginRaw：已经补上默认值，部署脚本的换行统一成 \n。 */
public record VolcanoDeployConfig(
    String instanceId, String appName, String deployScript, String runAs, int timeoutSeconds) {

}
