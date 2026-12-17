package firefly.volcano.exception;

/**
 * 部署插件的错误码。
 *
 * <p>前一组由接口返回；后一组记在部署记录的 error_code 里，说明部署为什么失败。取下载地址失败时，
 * 部署记录里是制品库服务的错误码（ARTIFACT_*），不在这里列出。
 */
public final class VolcanoErrorCodes {

    /** 没有配置 AK/SK。创建流水线时由接口返回，执行时记在部署记录里。 */
    public static final String NOT_CONFIGURED = "VOLCANO_NOT_CONFIGURED";

    /** 实例不在白名单里。创建流水线时由接口返回，执行时记在部署记录里。 */
    public static final String INSTANCE_NOT_ALLOWED = "VOLCANO_INSTANCE_NOT_ALLOWED";

    public static final String DEPLOY_CONFIG_INVALID = "VOLCANO_DEPLOY_CONFIG_INVALID";
    public static final String TRIGGER_ORIGIN_INVALID = "VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID";
    public static final String INSTANCE_NOT_FOUND = "VOLCANO_INSTANCE_NOT_FOUND";
    public static final String INSTANCE_NOT_SUPPORTED = "VOLCANO_INSTANCE_NOT_SUPPORTED";
    public static final String AGENT_NOT_RUNNING = "VOLCANO_AGENT_NOT_RUNNING";
    public static final String DEPLOYMENT_NOT_FOUND = "VOLCANO_DEPLOYMENT_NOT_FOUND";
    public static final String API_FAILED = "VOLCANO_API_FAILED";

    // 命令没有发出。
    public static final String ARTIFACT_MISSING = "VOLCANO_DEPLOY_ARTIFACT_MISSING";
    public static final String COMMAND_INVALID = "VOLCANO_COMMAND_INVALID";
    public static final String COMMAND_TOO_LARGE = "VOLCANO_COMMAND_TOO_LARGE";
    public static final String RUN_COMMAND_REJECTED = "VOLCANO_RUN_COMMAND_REJECTED";

    /** 不确定命令有没有发出，没有重发。 */
    public static final String DISPATCH_UNKNOWN = "VOLCANO_DISPATCH_UNKNOWN";

    // 命令已经发出。
    public static final String RESULT_UNKNOWN = "VOLCANO_DEPLOY_RESULT_UNKNOWN";
    public static final String DELIVERY_TIMEOUT = "VOLCANO_DEPLOY_DELIVERY_TIMEOUT";
    public static final String COMMAND_TIMEOUT = "VOLCANO_DEPLOY_COMMAND_TIMEOUT";
    public static final String COMMAND_FAILED = "VOLCANO_DEPLOY_COMMAND_FAILED";
    public static final String DEPLOY_LOCKED = "VOLCANO_DEPLOY_LOCKED";
    public static final String TOOL_MISSING = "VOLCANO_DEPLOY_TOOL_MISSING";
    public static final String DOWNLOAD_FAILED = "VOLCANO_DEPLOY_DOWNLOAD_FAILED";
    public static final String VERIFY_FAILED = "VOLCANO_DEPLOY_VERIFY_FAILED";
    public static final String PREPARE_FAILED = "VOLCANO_DEPLOY_PREPARE_FAILED";
    public static final String SCRIPT_FAILED = "VOLCANO_DEPLOY_SCRIPT_FAILED";

    private VolcanoErrorCodes() {
    }
}
