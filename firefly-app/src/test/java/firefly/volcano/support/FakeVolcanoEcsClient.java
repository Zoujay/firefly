package firefly.volcano.support;

import firefly.artifact.support.NoTransaction;
import firefly.volcano.client.CloudAssistantStatus;
import firefly.volcano.client.DispatchedCommand;
import firefly.volcano.client.InvocationResult;
import firefly.volcano.client.RunCommandSpec;
import firefly.volcano.client.VolcanoApiException;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.client.VolcanoEcsClient;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * 假的云助手：测试决定每个接口返回什么或者抛出什么，它记下被怎样调用过。默认情况下实例在线，
 * 命令一发出就已经成功。与真实的实现一样，在事务里调用会被拒绝。
 */
public class FakeVolcanoEcsClient implements VolcanoEcsClient {

    private final List<RunCommandSpec> commands = new CopyOnWriteArrayList<>();
    private final List<String> statusQueries = new CopyOnWriteArrayList<>();
    private final List<String> lookups = new CopyOnWriteArrayList<>();
    private final List<String> resultQueries = new CopyOnWriteArrayList<>();

    private volatile Function<String, Optional<CloudAssistantStatus>> statusHandler;
    private volatile Function<RunCommandSpec, DispatchedCommand> runCommandHandler;
    private volatile Function<String, Optional<String>> lookupHandler;
    private volatile Function<String, Optional<InvocationResult>> resultHandler;

    public FakeVolcanoEcsClient() {
        reset();
    }

    public final void reset() {
        commands.clear();
        statusQueries.clear();
        lookups.clear();
        resultQueries.clear();
        statusHandler =
            instanceId ->
                Optional.of(
                    new CloudAssistantStatus(
                        instanceId, "Linux", "Running", "1.0.0", "2026-12-17T08:10:00Z"));
        runCommandHandler =
            spec -> {
                int number = commands.size();
                return new DispatchedCommand("ivk-" + number, "req-" + number);
            };
        lookupHandler = invocationName -> Optional.empty();
        resultHandler = invocationId -> Optional.of(finished("Success", 0, "deployed\n"));
    }

    // ---- 编排 ----

    public void onStatus(Function<String, Optional<CloudAssistantStatus>> handler) {
        statusHandler = handler;
    }

    public void onRunCommand(Function<RunCommandSpec, DispatchedCommand> handler) {
        runCommandHandler = handler;
    }

    public void onLookup(Function<String, Optional<String>> handler) {
        lookupHandler = handler;
    }

    public void onResult(Function<String, Optional<InvocationResult>> handler) {
        resultHandler = handler;
    }

    public static InvocationResult finished(String status, Integer exitCode, String output) {
        return new InvocationResult(
            status,
            exitCode,
            "",
            "",
            Base64.getEncoder().encodeToString(output.getBytes(StandardCharsets.UTF_8)),
            "2026-12-17T08:10:01Z",
            "2026-12-17T08:10:09Z");
    }

    public static InvocationResult running() {
        return new InvocationResult("Running", null, "", "", "", "2026-12-17T08:10:01Z", "");
    }

    public static VolcanoApiException failure(String operation, Kind kind) {
        return switch (kind) {
            case REJECTED ->
                new VolcanoApiException(
                    operation, kind, 403, "AccessDenied", "no permission", "req-denied", "");
            case THROTTLED ->
                new VolcanoApiException(
                    operation, kind, 429, "Throttling", "slow down", "req-throttled", "");
            case UNKNOWN ->
                new VolcanoApiException(
                    operation, kind, 0, "", "", "", "java.net.SocketTimeoutException: timeout");
        };
    }

    // ---- 记录 ----

    public List<RunCommandSpec> commands() {
        return List.copyOf(commands);
    }

    public List<String> statusQueries() {
        return List.copyOf(statusQueries);
    }

    public List<String> lookups() {
        return List.copyOf(lookups);
    }

    public List<String> resultQueries() {
        return List.copyOf(resultQueries);
    }

    // ---- VolcanoEcsClient ----

    @Override
    public Optional<CloudAssistantStatus> describeCloudAssistantStatus(String instanceId) {
        NoTransaction.require("describeCloudAssistantStatus");
        statusQueries.add(instanceId);
        return statusHandler.apply(instanceId);
    }

    @Override
    public DispatchedCommand runCommand(RunCommandSpec spec) {
        NoTransaction.require("runCommand");
        commands.add(spec);
        return runCommandHandler.apply(spec);
    }

    @Override
    public Optional<String> findInvocationIdByName(String invocationName) {
        NoTransaction.require("findInvocationIdByName");
        lookups.add(invocationName);
        return lookupHandler.apply(invocationName);
    }

    @Override
    public Optional<InvocationResult> describeInvocationResult(
        String invocationId, String instanceId) {
        NoTransaction.require("describeInvocationResult");
        resultQueries.add(invocationId);
        return resultHandler.apply(invocationId);
    }
}
