package firefly.volcano.plugin;

import firefly.bean.dto.JobBuildContext;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.service.messagecenter.BusinessMessageUUID;
import firefly.service.pluginbuild.IPluginBuild;
import firefly.volcano.dao.VolcanoDeployBuildDao;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * 部署记录在 Plugin 框架这一侧的读写：建单和重试时插入一行，之后在消息事务里更新框架状态
 * （volcano_deploy_status）。Runner 自己的进度和结论由 VolcanoDeployRecordService 写。
 *
 * <p>框架状态只会被写成 Runner 已经写下的结论：{@link #triggerPluginBuild} 和
 * {@link #updatePluginBuild} 都要求记录已经是 FINISHED，并且结论相同。Runner 抛出异常时，
 * PluginExecutor 会把结果记成 FAILURE，而这时部署可能还没有结论，命令甚至还在目标机上执行，所以
 * 不能照单全收。拒绝之后 Job 保持 RUNNING，Job 消息成为 FAILURE，等人工重试。
 *
 * <p>对已有的行只使用按列的 UPDATE，不通过实体写回，原因见 {@link VolcanoDeployBuildEntity}。
 */
@Service
@Transactional
public class VolcanoDeployPluginBuild implements IPluginBuild {

    private final VolcanoDeployBuildDao buildDao;
    private final Clock clock;

    public VolcanoDeployPluginBuild(VolcanoDeployBuildDao buildDao, Clock clock) {
        this.buildDao = buildDao;
        this.clock = clock;
    }

    @Override
    public PluginType getPluginType() {
        return PluginType.VOLCANO_DEPLOY;
    }

    /** 当前的部署记录，也就是最近一次尝试的那一条；没有时为 null。 */
    @Override
    public Long getPluginBuildIDByJobBuildID(Long jobBuildID) {
        return buildDao
            .findFirstByJobBuildIdOrderByExecutionAttemptDesc(jobBuildID)
            .map(VolcanoDeployBuildEntity::getId)
            .orElse(null);
    }

    @Override
    public Long getJobBuildID(Long pluginBuildID) {
        return require(pluginBuildID).getJobBuildId();
    }

    /** 这时 artifact_trigger 还没有写入，所以不读取制品快照。 */
    @Override
    public Long savePluginBuild(JobBuildContext context) {
        return insert(
            context.getPluginID(),
            context.getJobBuildID(),
            context.getPipelineBuildID(),
            context.getExecutionAttempt());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void startPluginBuild(Long id, Integer executionAttempt) {
        if (buildDao.markRunning(id, executionAttempt) != 1) {
            throw new IllegalStateException(
                "Failed to start deployment: deployBuildId="
                    + id
                    + ", executionAttempt="
                    + executionAttempt);
        }
    }

    /** 新的一次尝试用新的一行，旧的留着核对：它的迟到写入也不会落到新的一行上。 */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void prepareRetry(Long jobBuildID, Integer executionAttempt) {
        VolcanoDeployBuildEntity current =
            buildDao
                .findFirstByJobBuildIdOrderByExecutionAttemptDesc(jobBuildID)
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "Deploy record not found: jobBuildId=" + jobBuildID));
        // 构建成为 FAILURE 时已经没有 Job 在运行，所以上一次要么有了结论，要么没有轮到它。
        if (current.getPhase() != DeployPhase.PENDING
            && current.getPhase() != DeployPhase.FINISHED) {
            throw new IllegalStateException(
                "The previous deployment is not finished: deployBuildId="
                    + current.getId()
                    + ", phase="
                    + current.getPhase());
        }
        insert(
            current.getPluginId(), jobBuildID, current.getPipelineBuildId(), executionAttempt);
    }

    @Override
    public Boolean updatePluginBuild(Long id, BuildStatus status, Integer executionAttempt) {
        return buildDao.updateTerminalStatus(id, executionAttempt, status, status.name()) == 1;
    }

    @Override
    public TriggerPluginMessage triggerPluginBuild(
        Long pluginBuildID, BuildStatus status, Integer executionAttempt) {
        VolcanoDeployBuildEntity build = require(pluginBuildID);
        if (build.getPhase() != DeployPhase.FINISHED || !status.name().equals(build.getResult())) {
            throw new IllegalStateException(
                "The deployment did not conclude with "
                    + status
                    + ": deployBuildId="
                    + pluginBuildID
                    + ", phase="
                    + build.getPhase()
                    + ", result='"
                    + build.getResult()
                    + "'. The cause is in the log of the plugin run; retry this Job message to"
                    + " continue the same deployment");
        }
        TriggerPluginMessage message = new TriggerPluginMessage();
        message
            .setPluginType(PluginType.VOLCANO_DEPLOY)
            .setMessageUUID(
                BusinessMessageUUID.plugin(
                    PluginType.VOLCANO_DEPLOY, pluginBuildID, executionAttempt, status))
            .setPluginBuildID(pluginBuildID)
            .setExecutionAttempt(executionAttempt)
            .setStatus(status);
        return message;
    }

    private Long insert(
        Long pluginId, Long jobBuildId, Long pipelineBuildId, Integer executionAttempt) {
        VolcanoDeployBuildEntity build =
            new VolcanoDeployBuildEntity()
                .setPluginId(pluginId)
                .setJobBuildId(jobBuildId)
                .setPipelineBuildId(pipelineBuildId)
                .setStatus(BuildStatus.PENDING)
                .setPhase(DeployPhase.PENDING)
                .setExecutionAttempt(executionAttempt)
                .setCreatedAt(
                    LocalDateTime.ofInstant(
                        clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC));
        return buildDao.save(build).getId();
    }

    private VolcanoDeployBuildEntity require(Long id) {
        return buildDao
            .findById(id)
            .orElseThrow(() -> new IllegalStateException("Deploy record not found: " + id));
    }
}
