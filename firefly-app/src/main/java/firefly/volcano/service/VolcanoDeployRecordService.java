package firefly.volcano.service;

import firefly.volcano.dao.VolcanoDeployBuildDao;
import firefly.volcano.dao.VolcanoDeployConfigDao;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * Runner 读写部署记录的入口：每个方法是一个各自提交的短事务。
 *
 * <p>所有写入都带着条件，返回 false 表示记录已经不是调用方看到的那个样子：另一次执行把它往前推了，
 * 或者自己上一次的写入其实已经提交、只是没有收到应答。调用方应当重新读取记录。
 */
@Service
public class VolcanoDeployRecordService {

    private static final int MAX_ERROR_CODE = 64;
    private static final int MAX_PROVIDER_ID = 128;

    private final VolcanoDeployBuildDao buildDao;
    private final VolcanoDeployConfigDao configDao;
    private final Clock clock;

    public VolcanoDeployRecordService(
        VolcanoDeployBuildDao buildDao, VolcanoDeployConfigDao configDao, Clock clock) {
        this.buildDao = buildDao;
        this.configDao = configDao;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public DeployRecord load(Long id) {
        VolcanoDeployBuildEntity build =
            buildDao
                .findById(id)
                .orElseThrow(() -> new IllegalStateException("Deploy record not found: " + id));
        VolcanoDeployConfigEntity config =
            configDao
                .findById(build.getPluginId())
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "Deploy config not found: " + build.getPluginId()));
        return new DeployRecord(build, config);
    }

    /** 认领：PENDING → DISPATCHING。返回 true 的那一次执行才可以发送命令。 */
    @Transactional
    public boolean claim(Long id, String invocationName, String releaseId) {
        return buildDao.claim(id, invocationName, releaseId, now()) == 1;
    }

    /** 命令已经发出：DISPATCHING → INVOKED。 */
    @Transactional
    public boolean markInvoked(Long id, String invocationId, String providerRequestId) {
        return buildDao.markInvoked(
            id, invocationId, truncate(providerRequestId, MAX_PROVIDER_ID), now())
            == 1;
    }

    /** 写下结论：expectedPhase → FINISHED。 */
    @Transactional
    public boolean finish(Long id, DeployPhase expectedPhase, DeployOutcome outcome) {
        return buildDao.finish(
            id,
            expectedPhase,
            outcome.result().name(),
            outcome.exitCode(),
            truncate(outcome.errorCode(), MAX_ERROR_CODE),
            outcome.errorMessage(),
            truncate(outcome.providerErrorCode(), MAX_PROVIDER_ID),
            outcome.providerErrorMessage(),
            truncate(outcome.providerRequestId(), MAX_PROVIDER_ID),
            outcome.commandOutput(),
            now())
            == 1;
    }

    /**
     * 记录已经有了结论，而调用方手里有命令的 InvocationId：补写进去，结论不变。这样能看到命令实际上
     * 发出了。
     */
    @Transactional
    public boolean fillInvocationId(Long id, String invocationId) {
        return buildDao.fillInvocationId(id, invocationId) == 1;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(
            clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    /** 错误码和 RequestId 来自别的服务，长度不由 Firefly 决定；超出列宽会让写入失败。 */
    private static String truncate(String value, int maxLength) {
        return value == null || value.length() <= maxLength
            ? value
            : value.substring(0, maxLength);
    }
}
