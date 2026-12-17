package firefly.volcano.service;

import firefly.constant.BuildStatus;
import firefly.volcano.bootstrap.OutputSanitizer;

import lombok.Builder;

/**
 * 一次部署的结论，以及写结论时一起写进部署记录的内容。
 *
 * <p>错误消息在这里统一脱敏和截断，所以不管它来自哪里，存进数据库的都是处理过的。命令输出由
 * {@link OutputSanitizer#sanitizeOutput} 处理之后再放进来。
 *
 * @param result SUCCESS 或 FAILURE
 * @param exitCode 命令的退出码；没有时为 null
 * @param errorCode 见 VolcanoErrorCodes；成功时是空字符串
 * @param providerRequestId RunCommand 那次调用的 RequestId；null 表示不改部署记录里原来的值
 * @param commandOutput 命令没有发出，或者没有拿到结果时为 null
 */
@Builder(toBuilder = true)
public record DeployOutcome(
    BuildStatus result,
    Integer exitCode,
    String errorCode,
    String errorMessage,
    String providerErrorCode,
    String providerErrorMessage,
    String providerRequestId,
    String commandOutput) {

    public DeployOutcome {
        if (result != BuildStatus.SUCCESS && result != BuildStatus.FAILURE) {
            throw new IllegalArgumentException("Deploy result must be terminal: " + result);
        }
        errorCode = errorCode == null ? "" : errorCode;
        errorMessage = OutputSanitizer.sanitizeMessage(errorMessage);
        providerErrorCode = providerErrorCode == null ? "" : providerErrorCode;
        providerErrorMessage = OutputSanitizer.sanitizeMessage(providerErrorMessage);
    }

    public static DeployOutcome failure(String errorCode, String errorMessage) {
        return builder()
            .result(BuildStatus.FAILURE)
            .errorCode(errorCode)
            .errorMessage(errorMessage)
            .build();
    }
}
