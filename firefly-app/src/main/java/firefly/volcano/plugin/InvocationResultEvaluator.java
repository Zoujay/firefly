package firefly.volcano.plugin;

import firefly.constant.BuildStatus;
import firefly.volcano.bootstrap.OutputSanitizer;
import firefly.volcano.client.InvocationResult;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.service.DeployOutcome;

import java.util.Optional;

/**
 * 由云助手返回的执行结果得出部署的结论。
 *
 * <p>先看状态和错误码，再看退出码。"退出码非 0"在云助手那里对应哪一种状态，文档没有说清楚，这个
 * 顺序对各种组合都成立。
 */
final class InvocationResultEvaluator {

    private static final String SUCCESS = "Success";
    private static final String FAILED = "Failed";
    private static final String TIMEOUT = "Timeout";
    private static final String DELIVERY_TIMEOUT = "TaskDeliveryTimeout";

    private InvocationResultEvaluator() {
    }

    /** 命令还没有结束（Pending、Running，以及不认识的状态）时为空。 */
    static Optional<DeployOutcome> evaluate(InvocationResult result) {
        String status = result.status();
        if (!SUCCESS.equals(status) && !FAILED.equals(status) && !TIMEOUT.equals(status)) {
            return Optional.empty();
        }
        return Optional.of(
            conclude(result).toBuilder()
                .exitCode(result.exitCode())
                .providerErrorCode(result.errorCode())
                .providerErrorMessage(result.errorMessage())
                .commandOutput(OutputSanitizer.sanitizeOutput(result.output()))
                .build());
    }

    private static DeployOutcome conclude(InvocationResult result) {
        if (TIMEOUT.equals(result.status())) {
            return DeployOutcome.failure(
                VolcanoErrorCodes.COMMAND_TIMEOUT,
                "the command exceeded its timeout and was terminated");
        }
        if (DELIVERY_TIMEOUT.equals(result.errorCode())) {
            return DeployOutcome.failure(
                VolcanoErrorCodes.DELIVERY_TIMEOUT,
                "the command was not delivered to the instance in time");
        }
        if (result.exitCode() != null && result.exitCode() != 0) {
            return exitFailure(result.exitCode());
        }
        if (SUCCESS.equals(result.status())) {
            return DeployOutcome.builder().result(BuildStatus.SUCCESS).build();
        }
        return DeployOutcome.failure(
            VolcanoErrorCodes.COMMAND_FAILED, "the command failed without an exit code");
    }

    /** 退出码的含义由 Bootstrap（volcano/bootstrap.sh）决定，两边要一起改。 */
    private static DeployOutcome exitFailure(int exitCode) {
        return switch (exitCode) {
            case 201 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.DEPLOY_LOCKED,
                    "another deployment of this application is running on the instance");
            case 202 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.TOOL_MISSING,
                    "a required tool is missing on the instance");
            case 203 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.DOWNLOAD_FAILED,
                    "the instance failed to download the artifact");
            case 204 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.VERIFY_FAILED,
                    "the downloaded file does not match the selected artifact");
            case 205 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.PREPARE_FAILED,
                    "the release could not be prepared on the instance");
            case 206 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.COMMAND_TIMEOUT,
                    "the deployment ran out of time before the command timeout");
            case 210 ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.SCRIPT_FAILED,
                    "deploy script exited with a code between 200 and 210");
            default ->
                DeployOutcome.failure(
                    VolcanoErrorCodes.SCRIPT_FAILED, "deploy script exited with " + exitCode);
        };
    }
}
