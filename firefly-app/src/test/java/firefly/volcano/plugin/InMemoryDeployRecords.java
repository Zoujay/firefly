package firefly.volcano.plugin;

import firefly.constant.BuildStatus;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;
import firefly.volcano.service.DeployOutcome;
import firefly.volcano.service.DeployRecord;
import firefly.volcano.service.VolcanoDeployRecordService;

import org.springframework.beans.BeanUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 一条部署记录的内存实现。更新条件与 VolcanoDeployBuildDao 里的 UPDATE 相同，读到的是副本，所以
 * Runner 看不到它读取之后的变化。两个钩子用来模拟数据库出错，参数是操作的名字：
 *
 * <ul>
 *   <li>beforeCommit 抛出异常：没有写入。
 *   <li>afterCommit 抛出异常：已经写入，但是没有收到应答。
 * </ul>
 */
class InMemoryDeployRecords extends VolcanoDeployRecordService {

    static final long ID = 12L;

    final VolcanoDeployBuildEntity build =
        new VolcanoDeployBuildEntity()
            .setId(ID)
            .setPluginId(7L)
            .setJobBuildId(22L)
            .setPipelineBuildId(5001L)
            .setStatus(BuildStatus.RUNNING)
            .setPhase(DeployPhase.PENDING)
            .setExecutionAttempt(1);

    final VolcanoDeployConfigEntity config =
        new VolcanoDeployConfigEntity()
            .setId(7L)
            .setJobConfigId(70L)
            .setInstanceId("i-ycexample0000000000")
            .setAppName("order-service")
            .setRunAs("deploy")
            .setTimeoutSeconds(120)
            .setDeployScript("systemctl restart order-service\n");

    /** 依次发生过的成功写入，例如 claim、finish:INVOKED。 */
    final List<String> writes = new ArrayList<>();

    Consumer<String> beforeCommit = operation -> {
    };
    Consumer<String> afterCommit = operation -> {
    };

    private final Clock clock;

    InMemoryDeployRecords(Clock clock) {
        super(null, null, clock);
        this.clock = clock;
    }

    @Override
    public synchronized DeployRecord load(Long id) {
        beforeCommit.accept("load");
        requireId(id);
        VolcanoDeployBuildEntity snapshot = new VolcanoDeployBuildEntity();
        BeanUtils.copyProperties(build, snapshot);
        return new DeployRecord(snapshot, config);
    }

    @Override
    public synchronized boolean claim(Long id, String invocationName, String releaseId) {
        return update(
            "claim",
            id,
            build.getPhase() == DeployPhase.PENDING,
            () ->
                build
                    .setPhase(DeployPhase.DISPATCHING)
                    .setInvocationName(invocationName)
                    .setReleaseId(releaseId)
                    .setDispatchStartedAt(now()));
    }

    @Override
    public synchronized boolean markInvoked(
        Long id, String invocationId, String providerRequestId) {
        return update(
            "markInvoked",
            id,
            build.getPhase() == DeployPhase.DISPATCHING,
            () ->
                build
                    .setPhase(DeployPhase.INVOKED)
                    .setInvocationId(invocationId)
                    .setProviderRequestId(providerRequestId)
                    .setInvokedAt(now()));
    }

    @Override
    public synchronized boolean finish(Long id, DeployPhase expectedPhase, DeployOutcome outcome) {
        return update(
            "finish:" + expectedPhase,
            id,
            build.getPhase() == expectedPhase,
            () -> {
                build
                    .setPhase(DeployPhase.FINISHED)
                    .setResult(outcome.result().name())
                    .setExitCode(outcome.exitCode())
                    .setErrorCode(outcome.errorCode())
                    .setErrorMessage(outcome.errorMessage())
                    .setProviderErrorCode(outcome.providerErrorCode())
                    .setProviderErrorMessage(outcome.providerErrorMessage())
                    .setCommandOutput(outcome.commandOutput())
                    .setFinishedAt(now());
                if (outcome.providerRequestId() != null) {
                    build.setProviderRequestId(outcome.providerRequestId());
                }
            });
    }

    @Override
    public synchronized boolean fillInvocationId(Long id, String invocationId) {
        return update(
            "fillInvocationId",
            id,
            build.getPhase() == DeployPhase.FINISHED && build.getInvocationId().isEmpty(),
            () -> build.setInvocationId(invocationId));
    }

    private boolean update(String operation, Long id, boolean matches, Runnable change) {
        requireId(id);
        beforeCommit.accept(operation);
        if (matches) {
            change.run();
            writes.add(operation);
        }
        afterCommit.accept(operation);
        return matches;
    }

    private static void requireId(Long id) {
        if (id != ID) {
            throw new IllegalArgumentException("unexpected deploy record " + id);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
