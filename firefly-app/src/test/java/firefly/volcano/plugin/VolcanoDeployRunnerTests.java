package firefly.volcano.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import firefly.artifact.exception.ArtifactException;
import firefly.artifact.service.ArtifactDeliveryService;
import firefly.artifact.service.ArtifactDownload;
import firefly.artifact.service.SelectedArtifact;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.service.pluginbuild.PluginExecution;
import firefly.volcano.bootstrap.BootstrapRenderer;
import firefly.volcano.client.DispatchedCommand;
import firefly.volcano.client.RunCommandSpec;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.client.VolcanoEcsClient;
import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.MutableClock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** 部署记录、云助手和时间都是假的；渲染命令用的是真实的实现。 */
@ExtendWith(OutputCaptureExtension.class)
class VolcanoDeployRunnerTests {

    private static final Instant START = Instant.parse("2026-12-17T08:10:00Z");
    private static final PluginExecution EXECUTION =
        new PluginExecution(PluginType.VOLCANO_DEPLOY, InMemoryDeployRecords.ID, 22L, 1);

    private static final String SIGNATURE = "X-Tos-Signature=0f1e2d3c";
    private static final String URL =
        "https://bucket.tos-cn-beijing.volces.com/demo/order-service-1.8.2.jar?" + SIGNATURE;

    private final MutableClock clock = new MutableClock(START);
    private final VolcanoProperties properties = new VolcanoProperties();
    private final InMemoryDeployRecords records = new InMemoryDeployRecords(clock);
    private final FakeVolcanoEcsClient ecs = new FakeVolcanoEcsClient();
    private final ArtifactDeliveryService artifacts = mock(ArtifactDeliveryService.class);

    /** 每次等待的时长；等待期间发生的事情写在 whilePaused 里。 */
    private final List<Duration> pauses = new ArrayList<>();
    private Consumer<Duration> whilePaused = duration -> {
    };

    @BeforeEach
    void selectAnArtifact() {
        select("order-service", "jar");
        when(artifacts.prepareDownload(5001L)).thenReturn(download());
    }

    @AfterEach
    void clearTheInterruptFlag() {
        Thread.interrupted();
    }

    // ---- 正常流程 ----

    @Test
    void deploysAndWaitsForTheResult() {
        AtomicInteger queries = new AtomicInteger();
        ecs.onResult(
            invocationId ->
                switch (queries.incrementAndGet()) {
                    case 1 -> Optional.empty();
                    case 2 -> Optional.of(FakeVolcanoEcsClient.running());
                    default -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "ok\n"));
                });

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("claim", "markInvoked", "finish:INVOKED"), records.writes);
        assertEquals(DeployPhase.FINISHED, records.build.getPhase());
        assertEquals("SUCCESS", records.build.getResult());
        assertEquals("ivk-1", records.build.getInvocationId());
        assertEquals("req-1", records.build.getProviderRequestId());
        assertEquals("20261217081000-12", records.build.getReleaseId());
        assertEquals(0, records.build.getExitCode());
        assertEquals("", records.build.getErrorCode());
        assertEquals("ok\n", records.build.getCommandOutput());
        assertEquals(utc(START), records.build.getDispatchStartedAt());
        assertEquals(utc(START.plusSeconds(6)), records.build.getFinishedAt());
        assertEquals(List.of("ivk-1", "ivk-1", "ivk-1"), ecs.resultQueries());
        assertEquals(List.of(Duration.ofSeconds(3), Duration.ofSeconds(3)), pauses);
        assertEquals(List.of(), ecs.lookups());
        // 框架状态由消息事务写，Runner 不碰。
        assertEquals(BuildStatus.RUNNING, records.build.getStatus());
    }

    @Test
    void sendsTheRenderedCommand() {
        run();

        RunCommandSpec spec = onlyCommand();
        assertEquals("i-ycexample0000000000", spec.instanceId());
        assertEquals("deploy", spec.username());
        assertEquals(120, spec.timeoutSeconds());
        assertTrue(spec.invocationName().matches("firefly-[0-9a-f]{32}"), spec.invocationName());
        assertEquals(records.build.getInvocationName(), spec.invocationName());
        assertEquals(
            "Firefly deploy: pipelineBuild=5001 jobBuild=22 attempt=1 app=order-service",
            spec.invocationDescription());

        String script = decode(spec.commandContent());
        assertTrue(script.contains("\nRELEASE_ID='20261217081000-12'\n"));
        assertTrue(script.contains("\nHANDLING='FILE'\n"));
        assertTrue(script.contains("\nEXECUTABLE='0'\n"));
        assertTrue(script.contains("\nTIMEOUT_SECONDS='120'\n"));
        assertTrue(script.contains("\nEXPECTED_SIZE='100'\n"));
        assertTrue(
            script.contains("\nEXPECTED_SHA256='" + "0123456789abcdef".repeat(4) + "'\n"));
        assertTrue(script.contains("\nexport FIREFLY_PIPELINE_BUILD_ID='5001'\n"));
        assertEquals("order-service", decoded(script, "APP_NAME=\"$(b64 '"));
        assertEquals("/opt/firefly", decoded(script, "ROOT_DIR=\"$(b64 '"));
        assertEquals("order-service.jar", targetName(script));
        assertEquals(
            "order-service-1.8.2.jar", decoded(script, "FIREFLY_ARTIFACT_NAME=\"$(b64 '"));
        assertEquals("1.8.2", decoded(script, "FIREFLY_ARTIFACT_VERSION=\"$(b64 '"));
        assertEquals("systemctl restart order-service\n", decoded(script, "\nb64 '"));
        // 请求头也要带到目标机上：它是签过名的，少了它 TOS 会拒绝下载。
        assertEquals(
            "url = \"" + URL + "\"\nheader = \"If-Match: \\\"etag\\\"\"\n",
            decoded(script, "http_code=\"$(b64 '"));
    }

    /** 目标文件名不带版本号；没有扩展名的是二进制，需要执行权限。 */
    @ParameterizedTest
    @CsvSource({
        "order-service, war, FILE, 0, order-service.war",
        "gateway, '', FILE, 1, gateway",
        "billing, tar.gz, TAR_GZ, 0, billing.tar.gz",
        "billing, zip, ZIP, 0, billing.zip"
    })
    void choosesTheHandlingByExtension(
        String uploadName,
        String extension,
        String handling,
        String executable,
        String targetName) {
        select(uploadName, extension);

        run();

        String script = decode(onlyCommand().commandContent());
        assertTrue(script.contains("\nHANDLING='" + handling + "'\n"));
        assertTrue(script.contains("\nEXECUTABLE='" + executable + "'\n"));
        assertEquals(targetName, targetName(script));
    }

    @Test
    void recordsAFailedDeployScript() {
        ecs.onResult(
            invocationId ->
                Optional.of(
                    FakeVolcanoEcsClient.finished("Failed", 3, "cannot restart " + URL)));

        assertEquals(BuildStatus.FAILURE, run());

        assertFinished("INVOKED", VolcanoErrorCodes.SCRIPT_FAILED, "deploy script exited with 3");
        assertEquals(3, records.build.getExitCode());
        assertEquals(
            "cannot restart https://bucket.tos-cn-beijing.volces.com/demo/"
                + "order-service-1.8.2.jar?<redacted>",
            records.build.getCommandOutput());
    }

    @Test
    void recordsACommandTimeout() {
        ecs.onResult(
            invocationId ->
                Optional.of(FakeVolcanoEcsClient.finished("Timeout", null, "waiting\n")));

        assertEquals(BuildStatus.FAILURE, run());

        assertFinished(
            "INVOKED",
            VolcanoErrorCodes.COMMAND_TIMEOUT,
            "the command exceeded its timeout and was terminated");
        assertEquals("waiting\n", records.build.getCommandOutput());
    }

    // ---- 准备失败：没有认领，也没有发送 ----

    @Test
    void doesNotSendWhenTheDownloadUrlIsUnavailable() {
        when(artifacts.prepareDownload(5001L))
            .thenThrow(
                new ArtifactException(
                    HttpStatus.CONFLICT, "ARTIFACT_OVERWRITTEN", "the SNAPSHOT was replaced"));

        assertEquals(BuildStatus.FAILURE, run());

        assertNotSent("ARTIFACT_OVERWRITTEN", "the SNAPSHOT was replaced");
    }

    @Test
    void doesNotSendWithoutASelectedArtifact() {
        when(artifacts.findSelectedArtifact(5001L)).thenReturn(Optional.empty());

        assertEquals(BuildStatus.FAILURE, run());

        assertNotSent(
            VolcanoErrorCodes.ARTIFACT_MISSING, "Pipeline build has no selected artifact: 5001");
    }

    /** 白名单可能在创建流水线之后改过。 */
    @Test
    void doesNotSendToAnInstanceThatIsNoLongerAllowed() {
        properties.getDeploy().setAllowedInstanceIds(List.of("i-other"));

        assertEquals(BuildStatus.FAILURE, run());

        assertNotSent(
            VolcanoErrorCodes.INSTANCE_NOT_ALLOWED,
            "Instance is not in firefly.volcano.deploy.allowed-instance-ids:"
                + " i-ycexample0000000000");
        verify(artifacts, never()).prepareDownload(any());
    }

    @Test
    void doesNotSendWithoutCredentials() {
        assertEquals(BuildStatus.FAILURE, runner(null).run(EXECUTION));

        assertNotSent(
            VolcanoErrorCodes.NOT_CONFIGURED,
            "Volcano ECS credentials are not configured on the pipeline service");
    }

    @Test
    void doesNotSendACommandThatIsTooLarge() {
        records.config.setDeployScript("x".repeat(10_000));

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(VolcanoErrorCodes.COMMAND_TOO_LARGE, records.build.getErrorCode());
        assertEquals(List.of("finish:PENDING"), records.writes);
        assertEquals(List.of(), ecs.commands());
    }

    // ---- RunCommand 失败 ----

    @ParameterizedTest
    @CsvSource({
        "REJECTED, AccessDenied, no permission, req-denied",
        "THROTTLED, Throttling, slow down, req-throttled"
    })
    void failsWhenTheCommandIsRejected(
        Kind kind, String providerCode, String providerMessage, String requestId) {
        ecs.onRunCommand(
            spec -> {
                throw FakeVolcanoEcsClient.failure("RunCommand", kind);
            });

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(List.of("claim", "finish:DISPATCHING"), records.writes);
        assertEquals(VolcanoErrorCodes.RUN_COMMAND_REJECTED, records.build.getErrorCode());
        assertEquals(providerCode, records.build.getProviderErrorCode());
        assertEquals(providerMessage, records.build.getProviderErrorMessage());
        assertEquals(requestId, records.build.getProviderRequestId());
        assertTrue(records.build.getErrorMessage().contains(providerMessage));
        assertEquals(1, ecs.commands().size(), "the command must not be sent again");
        assertEquals(List.of(), ecs.lookups());
        assertEquals(List.of(), pauses);
    }

    @Test
    void findsTheCommandByNameWhenItIsUnknownWhetherItWasSent() {
        loseTheReplyOfRunCommand();
        AtomicInteger lookups = new AtomicInteger();
        ecs.onLookup(
            name ->
                switch (lookups.incrementAndGet()) {
                    case 1 -> Optional.empty();
                    case 2 -> throw FakeVolcanoEcsClient.failure("Describe", Kind.UNKNOWN);
                    case 3 -> throw FakeVolcanoEcsClient.failure("Describe", Kind.THROTTLED);
                    case 4 -> throw FakeVolcanoEcsClient.failure("Describe", Kind.REJECTED);
                    default -> Optional.of("ivk-found");
                });

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("claim", "markInvoked", "finish:INVOKED"), records.writes);
        assertEquals("ivk-found", records.build.getInvocationId());
        assertEquals("", records.build.getErrorCode());
        String name = onlyCommand().invocationName();
        assertEquals(List.of(name, name, name, name, name), ecs.lookups());
        assertEquals(List.of("ivk-found"), ecs.resultQueries());
        // 自己刚发出去的，不需要等别人，马上就查。
        assertEquals(START.plusSeconds(12), clock.instant());
    }

    @Test
    void givesUpWhenTheCommandIsNotFound() {
        loseTheReplyOfRunCommand();

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(List.of("claim", "finish:DISPATCHING"), records.writes);
        assertEquals(VolcanoErrorCodes.DISPATCH_UNKNOWN, records.build.getErrorCode());
        String message = records.build.getErrorMessage();
        assertTrue(message.contains("java.net.SocketTimeoutException: timeout"), message);
        assertTrue(
            message.contains("no invocation with this name was found within 30s"), message);
        assertEquals("", records.build.getInvocationId());
        assertEquals(1, ecs.commands().size(), "the command must not be sent again");
        assertEquals(11, ecs.lookups().size(), "every 3s for 30s, including both ends");
        assertEquals(START.plusSeconds(30), clock.instant());
    }

    @Test
    void givesUpWhenTheLookupKeepsBeingRejected() {
        loseTheReplyOfRunCommand();
        ecs.onLookup(
            name -> {
                throw FakeVolcanoEcsClient.failure("DescribeInvocations", Kind.REJECTED);
            });

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(VolcanoErrorCodes.DISPATCH_UNKNOWN, records.build.getErrorCode());
        assertEquals("AccessDenied", records.build.getProviderErrorCode());
        assertEquals("no permission", records.build.getProviderErrorMessage());
        assertEquals(1, ecs.commands().size());
        assertEquals(11, ecs.lookups().size(), "every 3s for 30s, including both ends");
    }

    // ---- 再次进入：都不发送命令 ----

    /** 上一次停在发送途中。那次调用可能还没有结束，所以先等它结束，再按名称查。 */
    @Test
    void resumesADispatchThatMayStillBeInProgress() {
        dispatchedBefore(Duration.ofSeconds(1));
        List<Instant> lookups = new ArrayList<>();
        ecs.onLookup(
            name -> {
                lookups.add(clock.instant());
                return Optional.of("ivk-found");
            });

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("firefly-previous"), ecs.lookups());
        // 连接 5 秒 + 读取 15 秒 + 余量 5 秒，从上一次认领时算起。
        assertEquals(List.of(START.plusSeconds(24)), lookups);
        assertEquals(List.of(), ecs.commands());
        assertEquals(List.of("markInvoked", "finish:INVOKED"), records.writes);
        assertEquals("ivk-found", records.build.getInvocationId());
    }

    @Test
    void resumesAnOldDispatchWithoutWaiting() {
        dispatchedBefore(Duration.ofHours(1));
        ecs.onLookup(name -> Optional.of("ivk-found"));

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of(), pauses);
        assertEquals(List.of(), ecs.commands());
    }

    @Test
    void concludesAnOldDispatchThatIsNotFound() {
        dispatchedBefore(Duration.ofHours(1));

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(VolcanoErrorCodes.DISPATCH_UNKNOWN, records.build.getErrorCode());
        assertTrue(
            records.build
                .getErrorMessage()
                .contains("a previous run stopped while sending the command"),
            records.build.getErrorMessage());
        assertEquals(List.of(), ecs.commands());
    }

    /** 等待期间，另一次执行拿到了 InvocationId：不用再按名称查。 */
    @Test
    void followsTheOtherRunWhenItFinishesDispatching() {
        dispatchedBefore(Duration.ofSeconds(1));
        whilePaused =
            duration -> {
                if (pauses.size() == 2) {
                    records.markInvoked(InMemoryDeployRecords.ID, "ivk-other", "req-other");
                }
            };

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of(), ecs.lookups());
        assertEquals(List.of("ivk-other"), ecs.resultQueries());
        assertEquals(List.of(), ecs.commands());
    }

    @Test
    void resumesWaitingForASentCommand() {
        invokedBefore(Duration.ofSeconds(30));

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("finish:INVOKED"), records.writes);
        assertEquals(List.of("ivk-previous"), ecs.resultQueries());
        assertEquals(List.of(), ecs.commands());
        verify(artifacts, never()).prepareDownload(any());
    }

    @ParameterizedTest
    @EnumSource(value = BuildStatus.class, names = {"SUCCESS", "FAILURE"})
    void returnsTheRecordedResult(BuildStatus result) {
        records.build
            .setPhase(DeployPhase.FINISHED)
            .setInvocationId("ivk-previous")
            .setResult(result.name());

        // 没有凭据也可以：已经有了结论，不需要再联系火山。
        assertEquals(result, runner(null).run(EXECUTION));

        assertEquals(List.of(), records.writes);
        assertEquals(List.of(), ecs.resultQueries());
        verify(artifacts, never()).prepareDownload(any());
    }

    // ---- 两次执行并发 ----

    /** 两次执行都读到 PENDING、都准备好了命令，只有认领成功的那一次可以发送。 */
    @Test
    void sendsTheCommandOnceWhenTwoRunsCompete() throws Exception {
        CyclicBarrier bothPrepared = new CyclicBarrier(2);
        when(artifacts.prepareDownload(5001L))
            .thenAnswer(
                invocation -> {
                    bothPrepared.await();
                    return download();
                });

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<BuildStatus> first = executor.submit(this::run);
            Future<BuildStatus> second = executor.submit(this::run);

            assertEquals(BuildStatus.SUCCESS, first.get());
            assertEquals(BuildStatus.SUCCESS, second.get());
        }

        assertEquals(1, ecs.commands().size());
        assertEquals(1, records.writes.stream().filter("claim"::equals).count());
        assertEquals(
            onlyCommand().invocationName(), records.build.getInvocationName());
    }

    /** 认领已经提交，只是没有收到应答：再写一次更新不到行，但记录上是自己刚生成的名称。 */
    @Test
    void recognizesItsOwnClaimWhenTheReplyIsLost() {
        records.afterCommit = failOnce("claim");

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("claim", "markInvoked", "finish:INVOKED"), records.writes);
        assertEquals(1, ecs.commands().size());
        assertEquals(
            records.build.getInvocationName(), onlyCommand().invocationName());
    }

    @Test
    void doesNotSendWhenAnotherRunHasClaimedTheRecord() {
        when(artifacts.prepareDownload(5001L))
            .thenAnswer(
                invocation -> {
                    records.claim(InMemoryDeployRecords.ID, "firefly-other", "r-other");
                    return download();
                });
        ecs.onLookup(name -> Optional.of("ivk-other"));

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of(), ecs.commands());
        assertEquals(List.of("firefly-other"), ecs.lookups());
        assertEquals("r-other", records.build.getReleaseId());
    }

    /** 这一次准备失败了，但另一次执行已经发出了命令：失败的结论不能盖住它。 */
    @Test
    void followsTheOtherRunWhenItsOwnPreparationFails() {
        when(artifacts.prepareDownload(5001L))
            .thenAnswer(
                invocation -> {
                    records.claim(InMemoryDeployRecords.ID, "firefly-other", "r-other");
                    records.markInvoked(InMemoryDeployRecords.ID, "ivk-other", "req-other");
                    throw new ArtifactException(
                        HttpStatus.BAD_GATEWAY, "ARTIFACT_SERVICE_UNAVAILABLE", "unavailable");
                });

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("claim", "markInvoked", "finish:INVOKED"), records.writes);
        assertEquals("", records.build.getErrorCode());
        assertEquals(List.of("ivk-other"), ecs.resultQueries());
        assertEquals(List.of(), ecs.commands());
    }

    /**
     * 这一次的 RunCommand 很久才返回，期间另一次执行按名称没有查到，已经写下了"不确定"的结论：
     * 采用那个结论，只补上 InvocationId。
     */
    @Test
    void keepsTheConclusionOfTheOtherRunAndFillsInTheInvocationId(CapturedOutput output) {
        ecs.onRunCommand(
            spec -> {
                records.build
                    .setPhase(DeployPhase.FINISHED)
                    .setResult("FAILURE")
                    .setErrorCode(VolcanoErrorCodes.DISPATCH_UNKNOWN);
                return new DispatchedCommand("ivk-late", "req-late");
            });

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(List.of("claim", "fillInvocationId"), records.writes);
        assertEquals("ivk-late", records.build.getInvocationId());
        assertEquals(VolcanoErrorCodes.DISPATCH_UNKNOWN, records.build.getErrorCode());
        assertEquals(List.of(), ecs.resultQueries());
        assertTrue(output.getAll().contains("although the record is already finished"));
    }

    // ---- 得不出结论：抛出异常，记录保持原样 ----

    @Test
    void doesNotConcludeWhenInterruptedWhileWaiting() {
        ecs.onResult(invocationId -> Optional.of(FakeVolcanoEcsClient.running()));
        whilePaused = duration -> Thread.currentThread().interrupt();

        assertThrows(IllegalStateException.class, this::run);

        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(List.of("claim", "markInvoked"), records.writes);
        assertEquals(DeployPhase.INVOKED, records.build.getPhase());
        assertEquals("", records.build.getResult());
    }

    @Test
    void doesNotSendWhenInterrupted() {
        when(artifacts.prepareDownload(5001L))
            .thenAnswer(
                invocation -> {
                    Thread.currentThread().interrupt();
                    return download();
                });

        assertThrows(IllegalStateException.class, this::run);

        assertEquals(List.of(), records.writes);
        assertEquals(List.of(), ecs.commands());
        assertEquals(DeployPhase.PENDING, records.build.getPhase());
    }

    /** 中断会让正在进行的远程调用失败，这样的失败不是部署的结论。 */
    @Test
    void doesNotConcludeFromAFailureCausedByAnInterruption() {
        when(artifacts.prepareDownload(5001L))
            .thenAnswer(
                invocation -> {
                    Thread.currentThread().interrupt();
                    throw new ArtifactException(
                        HttpStatus.BAD_GATEWAY, "ARTIFACT_SERVICE_UNAVAILABLE", "interrupted");
                });
        assertThrows(IllegalStateException.class, this::run);
        assertEquals(List.of(), records.writes);
        Thread.interrupted();

        doReturn(download()).when(artifacts).prepareDownload(5001L);
        ecs.onRunCommand(
            spec -> {
                Thread.currentThread().interrupt();
                throw FakeVolcanoEcsClient.failure("RunCommand", Kind.UNKNOWN);
            });
        assertThrows(IllegalStateException.class, this::run);
        assertEquals(List.of("claim"), records.writes);
        assertEquals(DeployPhase.DISPATCHING, records.build.getPhase());
        Thread.interrupted();

        // 服务重新启动之后重试同一条消息：接着上一次的状态处理，不再发送。
        ecs.onLookup(name -> Optional.of("ivk-found"));
        assertEquals(BuildStatus.SUCCESS, run());
        assertEquals(1, ecs.commands().size());
    }

    @Test
    void doesNotConcludeWhenTheDatabaseIsUnavailable() {
        AtomicInteger attempts = new AtomicInteger();
        records.beforeCommit =
            operation -> {
                if (operation.equals("finish:INVOKED")) {
                    attempts.incrementAndGet();
                    throw new DataAccessResourceFailureException("connection lost");
                }
            };

        assertThrows(DataAccessResourceFailureException.class, this::run);

        assertEquals(4, attempts.get(), "the first attempt and three retries");
        assertEquals(
            List.of(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1)), pauses);
        assertEquals(DeployPhase.INVOKED, records.build.getPhase());

        // 数据库恢复之后重试同一条消息，得到真正的结果。
        records.beforeCommit = operation -> {
        };
        assertEquals(BuildStatus.SUCCESS, run());
        assertEquals(1, ecs.commands().size());
    }

    @ParameterizedTest
    @CsvSource({"load", "claim", "markInvoked", "finish:INVOKED"})
    void survivesATemporaryDatabaseFailure(String operation) {
        records.beforeCommit = failOnce(operation);

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("claim", "markInvoked", "finish:INVOKED"), records.writes);
        assertEquals(1, ecs.commands().size());
        assertEquals(List.of(Duration.ofSeconds(1)), pauses);
    }

    /** 写入已经提交、只是没有收到应答时，重新读取记录就能接着走。 */
    @ParameterizedTest
    @CsvSource({"claim", "markInvoked", "finish:INVOKED"})
    void survivesALostDatabaseReply(String operation) {
        records.afterCommit = failOnce(operation);

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of("claim", "markInvoked", "finish:INVOKED"), records.writes);
        assertEquals(1, ecs.commands().size());
    }

    /** 命令可能正在目标机上执行，没有凭据只是说明现在看不到它。 */
    @Test
    void doesNotConcludeASentCommandWithoutCredentials() {
        invokedBefore(Duration.ofHours(1));
        assertThrows(IllegalStateException.class, () -> runner(null).run(EXECUTION));
        assertEquals(List.of(), records.writes);

        records.build.setPhase(DeployPhase.DISPATCHING);
        assertThrows(IllegalStateException.class, () -> runner(null).run(EXECUTION));
        assertEquals(List.of(), records.writes);
    }

    @Test
    void doesNotConcludeFromAnUnexpectedException() {
        ecs.onResult(
            invocationId -> {
                throw new IllegalArgumentException("a bug");
            });

        assertThrows(IllegalArgumentException.class, this::run);

        assertEquals(DeployPhase.INVOKED, records.build.getPhase());
    }

    // ---- 等待结果的期限 ----

    /** max-timeout 在流水线创建之后被调小：按现在的上限发送，也按它计算期限。 */
    @Test
    void limitsTheTimeoutToTheCurrentMaximum() {
        records.config.setTimeoutSeconds(400);
        properties.getDeploy().setDefaultTimeout(Duration.ofSeconds(60));
        properties.getDeploy().setMaxTimeout(Duration.ofSeconds(90));
        ecs.onResult(invocationId -> Optional.of(FakeVolcanoEcsClient.running()));

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(90, onlyCommand().timeoutSeconds());
        assertTrue(
            decode(onlyCommand().commandContent()).contains("\nTIMEOUT_SECONDS='90'\n"));
        assertEquals(START.plusSeconds(90 + 60), clock.instant());
        assertEquals(VolcanoErrorCodes.RESULT_UNKNOWN, records.build.getErrorCode());
    }

    @Test
    void keepsPollingWhileTheQueryFails() {
        AtomicInteger queries = new AtomicInteger();
        ecs.onResult(
            invocationId ->
                switch (queries.incrementAndGet()) {
                    case 1 -> throw FakeVolcanoEcsClient.failure("Describe", Kind.UNKNOWN);
                    case 2 -> throw FakeVolcanoEcsClient.failure("Describe", Kind.THROTTLED);
                    case 3 -> throw FakeVolcanoEcsClient.failure("Describe", Kind.REJECTED);
                    default -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, ""));
                });

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(4, queries.get());
    }

    @Test
    void givesUpAfterTheDeadline() {
        ecs.onResult(invocationId -> Optional.of(FakeVolcanoEcsClient.running()));

        assertEquals(BuildStatus.FAILURE, run());

        assertFinished(
            "INVOKED",
            VolcanoErrorCodes.RESULT_UNKNOWN,
            "The command was sent, but its result is unknown; it may still be running or may have"
                + " succeeded: the last reported status is Running");
        assertEquals(START.plusSeconds(120 + 60), clock.instant());
        assertEquals(61, ecs.resultQueries().size(), "every 3s for 180s, including both ends");
        assertNull(records.build.getCommandOutput());
    }

    /** 最后一次等待只到期限为止，到期限时还要再查一次。 */
    @Test
    void queriesOnceMoreAtTheDeadline() {
        properties.getDeploy().setPollInterval(Duration.ofSeconds(100));
        ecs.onResult(
            invocationId ->
                clock.instant().isBefore(START.plusSeconds(180))
                    ? Optional.empty()
                    : Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "")));

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(List.of(Duration.ofSeconds(100), Duration.ofSeconds(80)), pauses);
    }

    /** 例如没有查询的权限：不用等到期限。 */
    @Test
    void givesUpBeforeTheDeadlineWhenTheQueryKeepsBeingRejected() {
        ecs.onResult(
            invocationId -> {
                throw FakeVolcanoEcsClient.failure("DescribeInvocationResults", Kind.REJECTED);
            });

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(VolcanoErrorCodes.RESULT_UNKNOWN, records.build.getErrorCode());
        assertEquals("AccessDenied", records.build.getProviderErrorCode());
        assertEquals("no permission", records.build.getProviderErrorMessage());
        assertEquals("req-1", records.build.getProviderRequestId(), "still the one of RunCommand");
        assertEquals(START.plusSeconds(30), clock.instant());
        assertEquals(11, ecs.resultQueries().size(), "every 3s for 30s, including both ends");
    }

    /** 只有连续被拒绝才算：中间有一次别的回答（包括查不通），就重新计时。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void startsOverWhenTheQueryIsNotRejected(boolean answered) {
        AtomicInteger queries = new AtomicInteger();
        ecs.onResult(
            invocationId -> {
                if (queries.incrementAndGet() != 10) {
                    throw FakeVolcanoEcsClient.failure("Describe", Kind.REJECTED);
                }
                if (answered) {
                    return Optional.of(FakeVolcanoEcsClient.running());
                }
                throw FakeVolcanoEcsClient.failure("Describe", Kind.UNKNOWN);
            });

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(VolcanoErrorCodes.RESULT_UNKNOWN, records.build.getErrorCode());
        // 第 10 次在第 27 秒，重新计时从第 30 秒开始。
        assertEquals(START.plusSeconds(60), clock.instant());
    }

    /** 一直被拒绝时，期限仍然有效。 */
    @Test
    void givesUpAtTheDeadlineWhenTheQueryIsRejected() {
        invokedBefore(Duration.ofSeconds(170));
        ecs.onResult(
            invocationId -> {
                throw FakeVolcanoEcsClient.failure("DescribeInvocationResults", Kind.REJECTED);
            });

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals("AccessDenied", records.build.getProviderErrorCode());
        assertEquals(START.plusSeconds(10), clock.instant());
    }

    /** 服务停了很久之后再恢复：命令早就结束了，结果仍然查得到。 */
    @Test
    void queriesOnceEvenIfTheDeadlineHasPassed() {
        invokedBefore(Duration.ofDays(1));

        assertEquals(BuildStatus.SUCCESS, run());

        assertEquals(1, ecs.resultQueries().size());
        assertEquals(List.of(), pauses);
    }

    @Test
    void givesUpAfterOneQueryIfTheDeadlineHasPassed() {
        invokedBefore(Duration.ofDays(1));
        ecs.onResult(invocationId -> Optional.empty());

        assertEquals(BuildStatus.FAILURE, run());

        assertEquals(VolcanoErrorCodes.RESULT_UNKNOWN, records.build.getErrorCode());
        assertTrue(records.build.getErrorMessage().endsWith("no result has been reported"));
        assertEquals(1, ecs.resultQueries().size());
        assertEquals(List.of(), pauses);
    }

    // ---- 日志 ----

    @Test
    void doesNotLogTheCommandOrTheDownloadUrl(CapturedOutput output) {
        loseTheReplyOfRunCommand();
        ecs.onLookup(name -> Optional.of("ivk-found"));
        ecs.onResult(
            invocationId ->
                Optional.of(FakeVolcanoEcsClient.finished("Failed", 1, "the-command-output")));

        run();

        String logs = output.getAll();
        assertTrue(logs.contains("Deployment finished: deployBuildId=12"), logs);
        assertFalse(logs.contains(SIGNATURE), logs);
        assertFalse(logs.contains(onlyCommand().commandContent()), logs);
        assertFalse(logs.contains("systemctl restart"), logs);
        assertFalse(logs.contains("the-command-output"), logs);
    }

    // ---- 辅助方法 ----

    private BuildStatus run() {
        return runner(ecs).run(EXECUTION);
    }

    private VolcanoDeployRunner runner(VolcanoEcsClient client) {
        ObjectProvider<VolcanoEcsClient> provider =
            new ObjectProvider<>() {
                @Override
                public Stream<VolcanoEcsClient> stream() {
                    return Stream.ofNullable(client);
                }
            };
        return new VolcanoDeployRunner(
            records,
            new DeployCommandFactory(artifacts, new BootstrapRenderer(), properties, clock),
            properties,
            provider,
            clock,
            this::pause);
    }

    private synchronized void pause(Duration duration) throws InterruptedException {
        pauses.add(duration);
        clock.advance(duration);
        whilePaused.accept(duration);
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    private void select(String uploadName, String extension) {
        when(artifacts.findSelectedArtifact(5001L))
            .thenReturn(
                Optional.of(
                    new SelectedArtifact(
                        "demo",
                        uploadName + "-1.8.2" + (extension.isEmpty() ? "" : "." + extension),
                        uploadName,
                        "1.8.2",
                        extension,
                        false,
                        100,
                        "0123456789abcdef".repeat(4),
                        9L)));
    }

    private static ArtifactDownload download() {
        return new ArtifactDownload(
            URL,
            START.plusSeconds(900),
            Map.of("If-Match", "\"etag\""),
            "order-service-1.8.2.jar",
            100,
            "0123456789abcdef".repeat(4));
    }

    private void loseTheReplyOfRunCommand() {
        ecs.onRunCommand(
            spec -> {
                throw FakeVolcanoEcsClient.failure("RunCommand", Kind.UNKNOWN);
            });
    }

    /** 上一次执行认领之后就停了。 */
    private void dispatchedBefore(Duration ago) {
        records.build
            .setPhase(DeployPhase.DISPATCHING)
            .setInvocationName("firefly-previous")
            .setReleaseId("r-previous")
            .setDispatchStartedAt(utc(START.minus(ago)));
    }

    /** 上一次执行发出命令之后就停了。 */
    private void invokedBefore(Duration ago) {
        dispatchedBefore(ago);
        records.build.setPhase(DeployPhase.INVOKED).setInvocationId("ivk-previous");
    }

    private static Consumer<String> failOnce(String failing) {
        AtomicInteger failures = new AtomicInteger();
        return operation -> {
            if (operation.equals(failing) && failures.getAndIncrement() == 0) {
                throw new DataAccessResourceFailureException("connection lost");
            }
        };
    }

    private RunCommandSpec onlyCommand() {
        assertEquals(1, ecs.commands().size());
        return ecs.commands().getFirst();
    }

    private void assertFinished(String phase, String errorCode, String errorMessage) {
        assertEquals("finish:" + phase, records.writes.getLast());
        assertEquals("FAILURE", records.build.getResult());
        assertEquals(errorCode, records.build.getErrorCode());
        assertEquals(errorMessage, records.build.getErrorMessage());
    }

    /** 直接从 PENDING 写下失败的结论：没有认领，没有发送。 */
    private void assertNotSent(String errorCode, String errorMessage) {
        assertFinished("PENDING", errorCode, errorMessage);
        assertEquals(List.of("finish:PENDING"), records.writes);
        assertNull(records.build.getInvocationName());
        assertEquals(List.of(), ecs.commands());
        assertEquals(List.of(), pauses);
    }

    private static String targetName(String script) {
        return decoded(script, "TARGET_NAME=\"$(b64 '");
    }

    /** 以 Base64 嵌入的值：prefix 之后、下一个单引号之前的内容，解码之后返回。 */
    private static String decoded(String script, String prefix) {
        int start = script.indexOf(prefix);
        assertTrue(start >= 0, prefix);
        start += prefix.length();
        return decode(script.substring(start, script.indexOf('\'', start)));
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
