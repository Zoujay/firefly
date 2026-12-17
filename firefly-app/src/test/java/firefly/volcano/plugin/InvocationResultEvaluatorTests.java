package firefly.volcano.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.constant.BuildStatus;
import firefly.volcano.client.InvocationResult;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.service.DeployOutcome;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

class InvocationResultEvaluatorTests {

    @ParameterizedTest
    @ValueSource(strings = {"Pending", "Running", "", "Stopping"})
    void waitsWhileTheCommandHasNotFinished(String status) {
        assertTrue(InvocationResultEvaluator.evaluate(result(status, null, "")).isEmpty());
    }

    @Test
    void succeedsWhenTheStatusIsSuccess() {
        DeployOutcome outcome = evaluate(result("Success", 0, ""));

        assertEquals(BuildStatus.SUCCESS, outcome.result());
        assertEquals(0, outcome.exitCode());
        assertEquals("", outcome.errorCode());
        assertEquals("", outcome.errorMessage());
        assertEquals("deployed https://h/a?<redacted>", outcome.commandOutput());

        assertEquals(BuildStatus.SUCCESS, evaluate(result("Success", null, "")).result());
    }

    /** 状态是 Success，但退出码不是 0：以退出码为准。 */
    @Test
    void failsOnANonZeroExitCodeEvenIfTheStatusIsSuccess() {
        assertFailure(
            evaluate(result("Success", 3, "")),
            VolcanoErrorCodes.SCRIPT_FAILED,
            "deploy script exited with 3");
    }

    /** Timeout 先于其他条件，不管有没有退出码。 */
    @Test
    void reportsACommandTimeout() {
        for (Integer exitCode : new Integer[] {null, 0, 137}) {
            assertFailure(
                evaluate(result("Timeout", exitCode, "TaskTimeout")),
                VolcanoErrorCodes.COMMAND_TIMEOUT,
                "the command exceeded its timeout and was terminated");
        }
    }

    @Test
    void reportsACommandThatWasNotDelivered() {
        DeployOutcome outcome = evaluate(result("Failed", null, "TaskDeliveryTimeout"));

        assertFailure(
            outcome,
            VolcanoErrorCodes.DELIVERY_TIMEOUT,
            "the command was not delivered to the instance in time");
        assertEquals("TaskDeliveryTimeout", outcome.providerErrorCode());
        assertEquals("provider says no", outcome.providerErrorMessage());
    }

    @ParameterizedTest
    @CsvSource({
        "201, VOLCANO_DEPLOY_LOCKED",
        "202, VOLCANO_DEPLOY_TOOL_MISSING",
        "203, VOLCANO_DEPLOY_DOWNLOAD_FAILED",
        "204, VOLCANO_DEPLOY_VERIFY_FAILED",
        "205, VOLCANO_DEPLOY_PREPARE_FAILED",
        "206, VOLCANO_DEPLOY_COMMAND_TIMEOUT",
        "210, VOLCANO_DEPLOY_SCRIPT_FAILED",
        "1, VOLCANO_DEPLOY_SCRIPT_FAILED",
        "124, VOLCANO_DEPLOY_SCRIPT_FAILED",
        "255, VOLCANO_DEPLOY_SCRIPT_FAILED"
    })
    void mapsExitCodes(int exitCode, String errorCode) {
        DeployOutcome outcome = evaluate(result("Failed", exitCode, "ExitCodeNonzero"));

        assertEquals(BuildStatus.FAILURE, outcome.result());
        assertEquals(errorCode, outcome.errorCode());
        assertEquals(exitCode, outcome.exitCode());
        assertEquals("ExitCodeNonzero", outcome.providerErrorCode());
        assertEquals("deployed https://h/a?<redacted>", outcome.commandOutput());
    }

    @Test
    void reportsAFailureWithoutAnExitCode() {
        for (Integer exitCode : new Integer[] {null, 0}) {
            assertFailure(
                evaluate(result("Failed", exitCode, "InvocationFailed")),
                VolcanoErrorCodes.COMMAND_FAILED,
                "the command failed without an exit code");
        }
    }

    private static DeployOutcome evaluate(InvocationResult result) {
        return InvocationResultEvaluator.evaluate(result).orElseThrow();
    }

    private static void assertFailure(DeployOutcome outcome, String errorCode, String message) {
        assertEquals(BuildStatus.FAILURE, outcome.result());
        assertEquals(errorCode, outcome.errorCode());
        assertEquals(message, outcome.errorMessage());
    }

    private static InvocationResult result(String status, Integer exitCode, String errorCode) {
        return new InvocationResult(
            status,
            exitCode,
            errorCode,
            "provider says no",
            Base64.getEncoder()
                .encodeToString(
                    "deployed https://h/a?sig=1".getBytes(StandardCharsets.UTF_8)),
            "2026-12-17T08:00:00Z",
            "2026-12-17T08:00:09Z");
    }
}
