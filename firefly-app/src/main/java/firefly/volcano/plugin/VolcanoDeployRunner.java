package firefly.volcano.plugin;

import firefly.artifact.exception.ArtifactException;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.service.pluginbuild.IPluginRunner;
import firefly.service.pluginbuild.PluginExecution;
import firefly.volcano.client.DispatchedCommand;
import firefly.volcano.client.InvocationResult;
import firefly.volcano.client.RunCommandSpec;
import firefly.volcano.client.VolcanoApiException;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.client.VolcanoEcsClient;
import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.plugin.DeployCommandFactory.DeployCommand;
import firefly.volcano.service.DeployOutcome;
import firefly.volcano.service.DeployRecord;
import firefly.volcano.service.VolcanoDeployRecordService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 执行一次部署：准备命令，用云助手发送到目标实例，等到有结果为止。
 *
 * <p>全程不在事务里，类上不能加 {@code @Transactional}；部署记录的每一次读写都是
 * {@link VolcanoDeployRecordService} 里一个各自提交的短事务。
 *
 * <p>三条规则：
 *
 * <ul>
 *   <li><b>命令最多发送一次。</b>只有把记录从 PENDING 认领为 DISPATCHING 的那一次执行会调用
 *       RunCommand，并且只调用一次。不知道命令有没有发出时，按事先写下的作业名称去查，不重发。
 *   <li><b>只在记录是 FINISHED 时返回</b>，返回值就是记录里的结论。
 *   <li><b>得不出结论时抛出异常，记录保持原样</b>：读写记录失败、线程被中断、没有凭据因而无法
 *       继续等待，以及没有预料到的异常。这时 VolcanoDeployPluginBuild 会拒绝把 Job 记成失败，人工
 *       重试 Job 消息之后，从记录的当前状态接着处理。
 * </ul>
 *
 * <p>日志里只有 ID、作业名称和状态，没有命令正文、下载地址和命令输出。
 */
@Slf4j
@Component
public class VolcanoDeployRunner implements IPluginRunner {

    /** 读写数据库失败之后再试几次，每次间隔多久。 */
    private static final int MAX_DATABASE_RETRIES = 3;
    private static final Duration DATABASE_RETRY_DELAY = Duration.ofSeconds(1);

    /** 认领之后过了"一次调用的最长时间 + 这个余量"，那次 RunCommand 一定已经有了结果。 */
    private static final Duration DISPATCH_MARGIN = Duration.ofSeconds(5);

    private final VolcanoDeployRecordService records;
    private final DeployCommandFactory commandFactory;
    private final VolcanoProperties properties;
    private final ObjectProvider<VolcanoEcsClient> ecsClient;
    private final Clock clock;
    private final Sleeper sleeper;

    @Autowired
    VolcanoDeployRunner(
        VolcanoDeployRecordService records,
        DeployCommandFactory commandFactory,
        VolcanoProperties properties,
        ObjectProvider<VolcanoEcsClient> ecsClient,
        Clock clock) {
        this(records, commandFactory, properties, ecsClient, clock, Thread::sleep);
    }

    /** 测试用：时钟和等待一起换成假的。 */
    VolcanoDeployRunner(
        VolcanoDeployRecordService records,
        DeployCommandFactory commandFactory,
        VolcanoProperties properties,
        ObjectProvider<VolcanoEcsClient> ecsClient,
        Clock clock,
        Sleeper sleeper) {
        this.records = records;
        this.commandFactory = commandFactory;
        this.properties = properties;
        this.ecsClient = ecsClient;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    @Override
    public PluginType getPluginType() {
        return PluginType.VOLCANO_DEPLOY;
    }

    /**
     * 按记录当前的 phase 接着处理，直到 FINISHED。
     *
     * <p>下面的每一步要么得出结论，要么返回空，表示记录已经往前走了，需要重新读取。phase 只向前走，
     * 所以每个 phase 最多经过一次。
     */
    @Override
    public BuildStatus run(PluginExecution execution) {
        Long id = execution.pluginBuildID();
        Dispatch dispatch = new Dispatch();
        for (int pass = 0; pass < DeployPhase.values().length; pass++) {
            DeployRecord record = load(id);
            Optional<BuildStatus> result =
                switch (record.build().getPhase()) {
                    case PENDING -> deploy(record, dispatch);
                    case DISPATCHING -> lookUpInvocation(record, dispatch);
                    case INVOKED -> awaitResult(record);
                    case FINISHED -> Optional.of(existingResult(record, dispatch));
                };
            if (result.isPresent()) {
                return result.get();
            }
        }
        throw new IllegalStateException("Deploy record did not reach FINISHED: " + id);
    }

    /** PENDING：准备命令，认领，发送。准备失败时命令没有发出，直接写下失败的结论。 */
    private Optional<BuildStatus> deploy(DeployRecord record, Dispatch dispatch) {
        Long id = record.build().getId();
        VolcanoEcsClient client = ecsClient.getIfAvailable();
        if (client == null) {
            return finish(
                record,
                DeployPhase.PENDING,
                DeployOutcome.failure(
                    VolcanoErrorCodes.NOT_CONFIGURED,
                    "Volcano ECS credentials are not configured on the pipeline service"));
        }
        DeployCommand command;
        try {
            command = withRetry(() -> commandFactory.prepare(record));
        } catch (VolcanoException exception) {
            return finish(
                record,
                DeployPhase.PENDING,
                DeployOutcome.failure(exception.getCode(), exception.getMessage()));
        } catch (ArtifactException exception) {
            return finish(
                record,
                DeployPhase.PENDING,
                DeployOutcome.failure(exception.getCode(), exception.getMessage()));
        }

        requireNotInterrupted(id);
        if (!claim(id, command)) {
            return Optional.empty();
        }
        dispatch.invocationName = command.spec().invocationName();
        return send(record, client, command.spec(), dispatch);
    }

    /** 把记录从 PENDING 认领为 DISPATCHING。返回 false 时不能发送命令。 */
    private boolean claim(Long id, DeployCommand command) {
        String invocationName = command.spec().invocationName();
        if (withRetry(() -> records.claim(id, invocationName, command.releaseId()))) {
            return true;
        }
        // 没有更新到行，多半是另一次执行认领了。但如果记录上是这里刚生成的名称，说明认领其实已经
        // 成功，只是没有收到应答。
        VolcanoDeployBuildEntity current = load(id).build();
        return current.getPhase() == DeployPhase.DISPATCHING
            && invocationName.equals(current.getInvocationName());
    }

    /** 发送命令。只有这里调用 RunCommand，并且只在认领成功之后调用一次。 */
    private Optional<BuildStatus> send(
        DeployRecord record, VolcanoEcsClient client, RunCommandSpec spec, Dispatch dispatch) {
        Long id = record.build().getId();
        DispatchedCommand dispatched;
        try {
            dispatched = client.runCommand(spec);
        } catch (VolcanoApiException exception) {
            log.warn(
                "RunCommand did not return an InvocationId: deployBuildId={}, instanceId={},"
                    + " invocationName={}, error={}",
                id,
                spec.instanceId(),
                spec.invocationName(),
                exception.getMessage());
            dispatch.requestId = exception.getRequestId();
            if (exception.getKind() == Kind.UNKNOWN) {
                dispatch.unknownReason = exception.getMessage();
                return Optional.empty();
            }
            return finish(
                record,
                DeployPhase.DISPATCHING,
                failure(VolcanoErrorCodes.RUN_COMMAND_REJECTED, exception.getMessage(), exception)
                    .toBuilder()
                    .providerRequestId(dispatch.requestId)
                    .build());
        }
        log.info(
            "Deploy command sent: deployBuildId={}, instanceId={}, invocationName={},"
                + " invocationId={}, requestId={}",
            id,
            spec.instanceId(),
            spec.invocationName(),
            dispatched.invocationId(),
            dispatched.requestId());
        dispatch.requestId = dispatched.requestId();
        return markInvoked(id, dispatched.invocationId(), dispatch);
    }

    /** DISPATCHING：不知道命令有没有发出，按作业名称查找。查不到，或者查询失败，都不重发。 */
    private Optional<BuildStatus> lookUpInvocation(DeployRecord record, Dispatch dispatch) {
        VolcanoDeployBuildEntity build = record.build();
        Long id = build.getId();
        String invocationName = build.getInvocationName();
        VolcanoEcsClient client = requireClient(id);
        if (!invocationName.equals(dispatch.invocationName) && !waitForOtherDispatch(build)) {
            return Optional.empty();
        }

        Duration window = properties.getDeploy().getDispatchLookupWindow();
        Instant until = clock.instant().plus(window);
        VolcanoApiException failure;
        String problem;
        do {
            try {
                Optional<String> invocationId = client.findInvocationIdByName(invocationName);
                if (invocationId.isPresent()) {
                    log.info(
                        "Deploy command found by name: deployBuildId={}, invocationName={},"
                            + " invocationId={}",
                        id,
                        invocationName,
                        invocationId.get());
                    return markInvoked(id, invocationId.get(), dispatch);
                }
                failure = null;
                problem =
                    "no invocation with this name was found within " + window.toSeconds() + "s";
            } catch (VolcanoApiException exception) {
                log.warn(
                    "Looking up the deploy command failed: deployBuildId={}, invocationName={},"
                        + " error={}",
                    id,
                    invocationName,
                    exception.getMessage());
                failure = exception;
                problem = exception.getMessage();
            }
        } while (pauseUntil(until, id));
        return finish(
            record, DeployPhase.DISPATCHING, dispatchUnknown(dispatch, problem, failure));
    }

    /**
     * 记录是另一次执行认领的：它的 RunCommand 可能还没有返回，先等它把话说完。
     *
     * @return false 表示等待期间记录已经往前走了
     */
    private boolean waitForOtherDispatch(VolcanoDeployBuildEntity build) {
        Instant until =
            toInstant(build.getDispatchStartedAt())
                .plus(properties.getEcs().getCallTimeout())
                .plus(DISPATCH_MARGIN);
        while (pauseUntil(until, build.getId())) {
            if (load(build.getId()).build().getPhase() != DeployPhase.DISPATCHING) {
                return false;
            }
        }
        return true;
    }

    private static DeployOutcome dispatchUnknown(
        Dispatch dispatch, String problem, VolcanoApiException exception) {
        String reason =
            dispatch.unknownReason.isEmpty()
                ? "a previous run stopped while sending the command"
                : dispatch.unknownReason;
        return failure(
            VolcanoErrorCodes.DISPATCH_UNKNOWN,
            "It is unknown whether the command was sent, and it was not sent again: "
                + reason
                + "; "
                + problem,
            exception)
            .toBuilder()
            .providerRequestId(dispatch.requestId)
            .build();
    }

    /**
     * INVOKED：每隔几秒查询一次结果。先查询、再看期限，所以期限早就过了也会先查一次。
     *
     * <p>查询被拒绝一次还不能下结论：命令已经发出，现在放弃就再也不会去取它的结果了，而原因可能是
     * 暂时的，例如刚创建的作业还查不到。连续被拒绝 dispatch-lookup-window 那么久才提前放弃，不等到
     * 期限。
     */
    private Optional<BuildStatus> awaitResult(DeployRecord record) {
        VolcanoDeployBuildEntity build = record.build();
        Long id = build.getId();
        VolcanoEcsClient client = requireClient(id);
        Instant deadline =
            toInstant(build.getDispatchStartedAt())
                .plus(commandFactory.timeout(record.config()))
                .plus(properties.getDeploy().getWaitGrace());
        Instant until = deadline;
        VolcanoApiException failure;
        String problem;
        do {
            try {
                Optional<InvocationResult> result =
                    client.describeInvocationResult(
                        build.getInvocationId(), record.config().getInstanceId());
                Optional<DeployOutcome> outcome =
                    result.flatMap(InvocationResultEvaluator::evaluate);
                if (outcome.isPresent()) {
                    return finish(record, DeployPhase.INVOKED, outcome.get());
                }
                failure = null;
                problem =
                    result
                        .map(value -> "the last reported status is " + value.status())
                        .orElse("no result has been reported");
            } catch (VolcanoApiException exception) {
                log.warn(
                    "Reading the deploy result failed: deployBuildId={}, invocationId={},"
                        + " error={}",
                    id,
                    build.getInvocationId(),
                    exception.getMessage());
                failure = exception;
                problem = exception.getMessage();
            }
            // 从第一次被拒绝开始计时，中间有一次别的回答就取消。
            if (failure == null || failure.getKind() != Kind.REJECTED) {
                until = deadline;
            } else if (until.equals(deadline)) {
                Instant limit =
                    clock.instant().plus(properties.getDeploy().getDispatchLookupWindow());
                until = limit.isBefore(deadline) ? limit : deadline;
            }
        } while (pauseUntil(until, id));
        return finish(record, DeployPhase.INVOKED, resultUnknown(problem, failure));
    }

    private static DeployOutcome resultUnknown(String problem, VolcanoApiException exception) {
        return failure(
            VolcanoErrorCodes.RESULT_UNKNOWN,
            "The command was sent, but its result is unknown; it may still be running or may"
                + " have succeeded: "
                + problem,
            exception);
    }

    /** FINISHED：采用记录里的结论，不管它是谁写的。 */
    private BuildStatus existingResult(DeployRecord record, Dispatch dispatch) {
        VolcanoDeployBuildEntity build = record.build();
        if (build.getInvocationId().isEmpty() && !dispatch.invocationId.isEmpty()) {
            // 另一次执行已经以"不确定命令是否发出"结束，而这里刚拿到了 InvocationId。
            log.warn(
                "Deploy command was sent although the record is already finished:"
                    + " deployBuildId={}, invocationId={}, errorCode={}",
                build.getId(),
                dispatch.invocationId,
                build.getErrorCode());
            withRetry(() -> records.fillInvocationId(build.getId(), dispatch.invocationId));
        }
        return BuildStatus.valueOf(build.getResult());
    }

    /** 不管有没有更新到行，接下来都是重新读取记录，按它的 phase 继续，所以总是返回空。 */
    private Optional<BuildStatus> markInvoked(Long id, String invocationId, Dispatch dispatch) {
        dispatch.invocationId = invocationId;
        withRetry(() -> records.markInvoked(id, invocationId, dispatch.requestId));
        return Optional.empty();
    }

    /** 写下结论。没有更新到行说明记录已经往前走了，返回空。 */
    private Optional<BuildStatus> finish(
        DeployRecord record, DeployPhase expectedPhase, DeployOutcome outcome) {
        Long id = record.build().getId();
        requireNotInterrupted(id);
        if (!withRetry(() -> records.finish(id, expectedPhase, outcome))) {
            return Optional.empty();
        }
        log.info(
            "Deployment finished: deployBuildId={}, instanceId={}, result={}, errorCode={},"
                + " exitCode={}",
            id,
            record.config().getInstanceId(),
            outcome.result(),
            outcome.errorCode(),
            outcome.exitCode());
        return Optional.of(outcome.result());
    }

    /** 失败的结论；由火山的错误造成时，带上火山的错误码和消息。 */
    private static DeployOutcome failure(
        String errorCode, String errorMessage, VolcanoApiException exception) {
        DeployOutcome outcome = DeployOutcome.failure(errorCode, errorMessage);
        if (exception == null) {
            return outcome;
        }
        return outcome.toBuilder()
            .providerErrorCode(exception.getProviderCode())
            .providerErrorMessage(exception.getProviderMessage())
            .build();
    }

    private VolcanoEcsClient requireClient(Long id) {
        VolcanoEcsClient client = ecsClient.getIfAvailable();
        if (client == null) {
            throw new IllegalStateException(
                "Volcano ECS credentials are not configured; the deployment cannot be resumed: "
                    + id);
        }
        return client;
    }

    private DeployRecord load(Long id) {
        return withRetry(() -> records.load(id));
    }

    /**
     * 数据库暂时不可用时再试几次。写入失败时它可能其实已经提交，再写一次就更新不到行，调用方会重新
     * 读取记录，所以可以放心重试。
     */
    private <T> T withRetry(Supplier<T> operation) {
        for (int retries = 0; ; retries++) {
            try {
                return operation.get();
            } catch (DataAccessException | TransactionException exception) {
                if (retries == MAX_DATABASE_RETRIES) {
                    throw exception;
                }
                log.warn("Database access failed during a deployment, retrying", exception);
                pause(DATABASE_RETRY_DELAY);
            }
        }
    }

    /**
     * 等待一个 poll-interval，但不超过期限。
     *
     * @return false 表示期限已到，没有等待
     */
    private boolean pauseUntil(Instant deadline, Long id) {
        Duration remaining = Duration.between(clock.instant(), deadline);
        if (!remaining.isPositive()) {
            return false;
        }
        requireNotInterrupted(id);
        Duration interval = properties.getDeploy().getPollInterval();
        pause(remaining.compareTo(interval) < 0 ? remaining : interval);
        return true;
    }

    private void pause(Duration duration) {
        try {
            sleeper.sleep(duration);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a deployment");
        }
    }

    /** 线程被中断说明服务正在停止。这时的失败很可能是中断造成的，不能当成部署的结论。 */
    private static void requireNotInterrupted(Long id) {
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException(
                "Interrupted before the deployment was concluded: " + id);
        }
    }

    private static Instant toInstant(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC);
    }

    /** 这一次执行发送命令时知道的事情。部署记录上不一定有，所以单独记着。 */
    private static final class Dispatch {

        /** 这次执行认领时写下的作业名称；命令不是由它发送的时候为 null。 */
        private String invocationName;

        private String invocationId = "";
        private String requestId = "";

        /** RunCommand 的结果未知时的原因。 */
        private String unknownReason = "";
    }

    /** 等待。测试里换成假的，不真的等。 */
    @FunctionalInterface
    interface Sleeper {

        void sleep(Duration duration) throws InterruptedException;
    }
}
