package firefly.service.messagecenter;

import firefly.bean.dto.*;
import firefly.bean.dto.message.KafkaBusinessMessage;
import firefly.bean.dto.message.TriggerJobMessage;
import firefly.bean.dto.message.TriggerPipelineMessage;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.bean.dto.message.TriggerStageMessage;
import firefly.constant.BuildStatus;
import firefly.constant.KafkaConfiguration;
import firefly.constant.PluginType;
import firefly.service.jobbuild.IJobBuildService;
import firefly.service.jobconfig.IJobConfigService;
import firefly.service.jobconfig.IJobRelationService;
import firefly.service.outbox.OutboxService;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.pipelineconfig.IPipelineConfigService;
import firefly.service.pluginbuild.IPluginBuild;
import firefly.service.pluginbuild.PluginExecution;
import firefly.service.pluginparser.PluginServiceParser;
import firefly.service.stagebuild.IStageBuildService;
import firefly.service.stageconfig.IStageConfigService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Slf4j
@Service
@Transactional
public class MessageCenter {

    @Autowired
    private IPipelineBuildService pipelineBuildService;

    @Autowired
    private IPipelineConfigService pipelineConfigService;

    @Autowired
    private IStageConfigService stageConfigService;

    @Autowired
    private IStageBuildService stageBuildService;

    @Autowired
    private IJobBuildService jobBuildService;

    @Autowired
    private IJobConfigService jobConfigService;

    @Autowired
    private IJobRelationService jobRelationService;

    @Autowired
    private OutboxService outboxService;

    public Boolean onPipelineMessage(TriggerPipelineMessage pipelineMessage) {
        // 第 1 步：修改 Pipeline 状态
        Long pipelineBuildID = pipelineMessage.getPipelineBuildID();
        BuildStatus buildStatus = pipelineMessage.getBuildStatus();
        Integer executionAttempt = pipelineMessage.getExecutionAttempt();
        Boolean updated =
            pipelineBuildService.updatePipelineBuildStatus(
                pipelineBuildID, buildStatus, executionAttempt);
        if (!Boolean.TRUE.equals(updated)) {
            throw new IllegalStateException(
                "Failed to update pipeline build: pipelineBuildID="
                    + pipelineBuildID
                    + ", status="
                    + buildStatus);
        }
        if (buildStatus.equals(BuildStatus.SUCCESS)) {
            return true;
        }
        if (buildStatus.equals(BuildStatus.FAILURE)) {
            return true;
        }
        // 生成 Stage 消息
        TriggerStageMessage triggerStageMessage =
            this.assembleTriggerStageMessage(pipelineBuildID, buildStatus);
        send(KafkaConfiguration.STAGE_TOPIC, triggerStageMessage);
        return true;
    }

    public Boolean onStageMessage(TriggerStageMessage stageMessage) {
        // 第 1 步：修改 Stage 状态
        Long stageBuildID = stageMessage.getStageBuildID();
        StageBuildDto stageBuildDto = stageBuildService.getStageBuildByID(stageBuildID);
        Long stageConfigID = stageBuildDto.getStageConfigID();
        Long pipelineBuildID = stageBuildDto.getPipelineBuildID();
        BuildStatus buildStatus = stageMessage.getBuildStatus();
        Integer executionAttempt = stageMessage.getExecutionAttempt();
        Boolean updated =
            stageBuildService.updateStageBuildStatusByID(
                buildStatus, stageBuildID, executionAttempt);
        if (!Boolean.TRUE.equals(updated)) {
            throw new IllegalStateException(
                "Failed to update stage build: stageBuildID="
                    + stageBuildID
                    + ", status="
                    + buildStatus);
        }
        StageConfigDto stageConfigDto = stageConfigService.getStageConfigByID(stageConfigID);
        Long pipelineID = stageConfigDto.getPipelineID();
        if (buildStatus.equals(BuildStatus.SUCCESS)) {

            List<StageConfigDto> stageConfigDtos =
                stageConfigService.getStageConfigsByPipelineID(pipelineID);
            int currentStageIndex = -1;
            for (int i = 0; i < stageConfigDtos.size(); i++) {
                if (stageConfigID.equals(stageConfigDtos.get(i).getId())) {
                    currentStageIndex = i;
                    break;
                }
            }
            if (currentStageIndex < 0) {
                throw new IllegalStateException(
                    "Stage config "
                        + stageConfigID
                        + " does not belong to pipeline "
                        + pipelineID);
            }
            StageBuildDto nextStageBuild = null;
            for (int i = currentStageIndex + 1; i < stageConfigDtos.size(); i++) {
                Long nextStageConfigID = stageConfigDtos.get(i).getId();
                StageBuildDto candidate =
                    stageBuildService.getStageBuildByStageConfigIDAndPipelineBuildID(
                        nextStageConfigID, pipelineBuildID);
                if (candidate == null) {
                    throw new IllegalStateException(
                        "Stage build not found: pipelineBuildID="
                            + pipelineBuildID
                            + ", stageConfigID="
                            + nextStageConfigID);
                }
                if (candidate.getStatus() != BuildStatus.SUCCESS) {
                    nextStageBuild = candidate;
                    break;
                }
            }
            if (nextStageBuild == null) {
                TriggerPipelineMessage triggerPipelineMessage = new TriggerPipelineMessage();
                triggerPipelineMessage
                    .setPipelineBuildID(pipelineBuildID)
                    .setMessageUUID(
                        BusinessMessageUUID.pipeline(
                            pipelineBuildID, executionAttempt, buildStatus))
                    .setBuildStatus(buildStatus)
                    .setExecutionAttempt(executionAttempt)
                    .setPipelineID(pipelineID);
                send(KafkaConfiguration.PIPELINE_TOPIC, triggerPipelineMessage);
            } else {
                TriggerStageMessage triggerStageMessage =
                    this.assembleTriggerStageByJobMessage(
                        nextStageBuild.getStageBuildID(),
                        BuildStatus.RUNNING,
                        nextStageBuild.getExecutionAttempt());
                send(KafkaConfiguration.STAGE_TOPIC, triggerStageMessage);
            }
            return true;
        }
        if (buildStatus.equals(BuildStatus.FAILURE)) {
            TriggerPipelineMessage triggerPipelineMessage = new TriggerPipelineMessage();
            triggerPipelineMessage
                .setPipelineBuildID(pipelineBuildID)
                .setMessageUUID(
                    BusinessMessageUUID.pipeline(
                        pipelineBuildID, executionAttempt, BuildStatus.FAILURE))
                .setBuildStatus(BuildStatus.FAILURE)
                .setExecutionAttempt(executionAttempt)
                .setPipelineID(pipelineID);
            send(KafkaConfiguration.PIPELINE_TOPIC, triggerPipelineMessage);
            return true;
        }
        // 组装 Job 消息
        List<TriggerJobMessage> jobMessages =
            this.assembleTriggerRunnableJobMessages(stageConfigID, stageBuildID);
        for (TriggerJobMessage jobMessage : jobMessages) {
            send(KafkaConfiguration.JOB_TOPIC, jobMessage);
        }
        if (jobMessages.isEmpty()) {
            completeStageIfReady(stageConfigID, stageBuildID, executionAttempt);
        }
        return true;
    }

    /**
     * 启动一个 Job：把 Job 及其 Plugin 构建标记为 RUNNING，并返回待执行的 Plugin 运行。
     *
     * <p>本方法加入 Inbox 消息事务，但不运行 Plugin。调用方先提交事务，借此归还池化连接并释放
     * Job 行锁，之后才通过 {@link firefly.service.pluginbuild.PluginExecutor} 运行 Plugin。
     * 运行结果经由 {@link #onPluginExecuted} 传回。
     *
     * <p>如果之前处理这条消息时已提交了 RUNNING 状态，却始终没有记录 Plugin 结果（进程崩溃，或记录
     * 结果时出错），那么在本次执行尝试下，该 Job 已经是 RUNNING。这种情况会接着处理，Plugin 重新
     * 运行一次；其他任何状态都视为错误。
     *
     * <p>如果 Stage 已经失败，或者 Stage 里已经有 Job 失败，这个 Job 不会启动，返回空：它保持
     * PENDING，等 Pipeline 重试时再运行。启动 Job 和处理 Job 终态结果（{@link #onJobMessage}）
     * 用同一把 Stage 行锁串行化，所以判断 Stage 是否结束时，不会漏掉一个正要启动的 Job。
     *
     * @return 待执行的 Plugin 运行；Job 没有启动时返回空。
     */
    public Optional<PluginExecution> startJob(TriggerJobMessage jobMessage) {
        Long jobBuildID = jobMessage.getJobBuildID();
        Integer executionAttempt = jobMessage.getExecutionAttempt();
        if (jobMessage.getBuildStatus() != BuildStatus.RUNNING) {
            throw new IllegalArgumentException(
                "Only Job RUNNING messages start a plugin: jobBuildID="
                    + jobBuildID
                    + ", status="
                    + jobMessage.getBuildStatus());
        }
        JobBuildDto jobBuildDto = jobBuildService.getJobBuildByID(jobBuildID);
        if (jobBuildDto == null) {
            throw new IllegalStateException("Job build not found: jobBuildID=" + jobBuildID);
        }
        Long stageBuildID = jobBuildDto.getStageBuildID();
        StageBuildDto stageBuildDto =
            stageBuildService.lockStageBuild(stageBuildID, executionAttempt);
        // 已经在运行的 Job（上一次处理被中断）必须跑完并上报结果，Stage 才能结束，所以不受
        // 下面这条限制。
        if (!isInterruptedRun(jobBuildDto, executionAttempt)
            && (stageBuildDto.getStatus() == BuildStatus.FAILURE
            || hasFailedJob(jobBuildService.getJobBuildsForUpdate(stageBuildID)))) {
            log.info(
                "Job build {} is not started because stage build {} has a failed job; it stays"
                    + " PENDING until the pipeline build is retried",
                jobBuildID,
                stageBuildID);
            return Optional.empty();
        }
        Boolean started =
            jobBuildService.updateJobBuildStatus(jobBuildID, BuildStatus.RUNNING, executionAttempt);
        if (!Boolean.TRUE.equals(started)) {
            if (!isInterruptedRun(jobBuildDto, executionAttempt)) {
                throw new IllegalStateException(
                    "Failed to start job build: jobBuildID="
                        + jobBuildID
                        + ", executionAttempt="
                        + executionAttempt);
            }
            log.warn(
                "Job build {} is already RUNNING for attempt {}; running its plugin again",
                jobBuildID,
                executionAttempt);
        }

        JobConfigDto jobConfigDto = jobConfigService.getJobConfigByID(jobBuildDto.getJobConfigID());
        PluginType pluginType = jobConfigDto.getPluginType();
        IPluginBuild pluginBuildService = requirePluginBuildService(pluginType);
        Long pluginBuildID = pluginBuildService.getPluginBuildIDByJobBuildID(jobBuildID);
        if (pluginBuildID == null || pluginBuildID <= 0L) {
            throw new IllegalStateException("Plugin build not found for jobBuildID=" + jobBuildID);
        }
        pluginBuildService.startPluginBuild(pluginBuildID, executionAttempt);
        return Optional.of(
            new PluginExecution(pluginType, pluginBuildID, jobBuildID, executionAttempt));
    }

    /**
     * 把一次已结束的 Plugin 运行记录为 Outbox 中的一条 Plugin 消息。它加入的短事务同时会把
     * Job RUNNING 这条 Inbox 消息标记为 SUCCESS，因此运行结果和 Inbox 状态一起提交。
     */
    public void onPluginExecuted(PluginExecution execution, BuildStatus result) {
        if (!isTerminalStatus(result)) {
            throw new IllegalArgumentException(
                "Plugin result must be terminal: pluginBuildID="
                    + execution.pluginBuildID()
                    + ", status="
                    + result);
        }
        TriggerPluginMessage pluginMessage =
            requirePluginBuildService(execution.pluginType())
                .triggerPluginBuild(
                    execution.pluginBuildID(), result, execution.executionAttempt());
        send(KafkaConfiguration.PLUGIN_TOPIC, pluginMessage);
    }

    /** 处理 Job 的 Plugin 上报的终态结果（SUCCESS 或 FAILURE）。 */
    public Boolean onJobMessage(TriggerJobMessage jobMessage) {
        // 第 1 步：修改 Job 状态
        Long jobBuildID = jobMessage.getJobBuildID();
        BuildStatus buildStatus = jobMessage.getBuildStatus();
        Integer executionAttempt = jobMessage.getExecutionAttempt();
        if (!isTerminalStatus(buildStatus)) {
            throw new IllegalArgumentException(
                "Job "
                    + buildStatus
                    + " messages are handled by startJob: jobBuildID="
                    + jobBuildID);
        }
        JobBuildDto jobBuildDto = jobBuildService.getJobBuildByID(jobBuildID);
        Long stageBuildID = jobBuildDto.getStageBuildID();
        // 同一个 Stage 下的所有 Job 终态结果，必须逐个更新并重新判断
        // Stage 是否完成。这把锁由外层的消息事务持有，直到该事务的
        // Outbox 写入提交为止。启动 Job 时（startJob）也要先拿这把锁。
        StageBuildDto stageBuildDto =
            stageBuildService.lockStageBuild(stageBuildID, executionAttempt);
        Boolean result =
            jobBuildService.updateJobBuildStatus(jobBuildID, buildStatus, executionAttempt);
        if (!Boolean.TRUE.equals(result)) {
            throw new IllegalStateException(
                "Failed to update job build: jobBuildID="
                    + jobBuildID
                    + ", status="
                    + buildStatus);
        }
        Long stageConfigID = stageBuildDto.getStageConfigID();
        // 加锁读：Stage 行锁住之后，这里能看到同一个 Stage 下其他 Job 已经提交的最新状态。
        List<JobBuildDto> jobBuilds = jobBuildService.getJobBuildsForUpdate(stageBuildID);
        if (!hasFailedJob(jobBuilds)) {
            // 这个 Job 成功了，Stage 里也没有失败的 Job：继续这条 Job Chain。
            JobBuildDto nextJobBuildDto =
                findNextRunnableJob(stageConfigID, stageBuildID, jobBuildDto.getJobConfigID());
            if (nextJobBuildDto != null) {
                TriggerJobMessage triggerJobMessage = new TriggerJobMessage();
                Long nextJobBuildID = nextJobBuildDto.getJobBuildID();
                triggerJobMessage.setMessageUUID(
                    BusinessMessageUUID.job(
                        nextJobBuildID,
                        nextJobBuildDto.getExecutionAttempt(),
                        BuildStatus.RUNNING));
                triggerJobMessage.setJobBuildID(nextJobBuildID);
                triggerJobMessage.setExecutionAttempt(nextJobBuildDto.getExecutionAttempt());
                triggerJobMessage.setBuildStatus(BuildStatus.RUNNING);
                send(KafkaConfiguration.JOB_TOPIC, triggerJobMessage);
                return true;
            }
        }

        // 走到这里，这条 Job Chain 已经停下：要么跑完了，要么 Stage 里有 Job 失败，不再启动后面的
        // Job。Stage 是否结束要看其他 Job Chain：只要还有 Job 在运行，就等它们有了结果再判断，
        // 这样 Stage 一旦失败，它下面就没有 Job 还在执行。
        Optional<BuildStatus> finishedStatus =
            jobBuildService.calculateFinishedStageStatus(stageConfigID, jobBuilds);
        if (finishedStatus.isEmpty()) {
            return true;
        }
        BuildStatus stageStatus = finishedStatus.get();
        Boolean transitioned =
            stageBuildService.transitionStageBuildStatus(
                stageBuildID, BuildStatus.RUNNING, stageStatus, executionAttempt);
        if (!Boolean.TRUE.equals(transitioned)) {
            log.debug(
                "Stage {} terminal transition has already been handled, target={}",
                stageBuildID,
                stageStatus);
            return true;
        }
        send(
            KafkaConfiguration.STAGE_TOPIC,
            assembleTriggerStageByJobMessage(stageBuildID, stageStatus, executionAttempt));
        return true;
    }

    private boolean isTerminalStatus(BuildStatus status) {
        return status == BuildStatus.SUCCESS || status == BuildStatus.FAILURE;
    }

    private static boolean hasFailedJob(List<JobBuildDto> jobBuilds) {
        for (JobBuildDto jobBuild : jobBuilds) {
            if (jobBuild.getStatus() == BuildStatus.FAILURE) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInterruptedRun(JobBuildDto jobBuildDto, Integer executionAttempt) {
        return jobBuildDto.getStatus() == BuildStatus.RUNNING
            && Objects.equals(jobBuildDto.getExecutionAttempt(), executionAttempt);
    }

    private static IPluginBuild requirePluginBuildService(PluginType pluginType) {
        IPluginBuild pluginBuildService = PluginServiceParser.PLUGIN_BUILD_MAP.get(pluginType);
        if (pluginBuildService == null) {
            throw new IllegalStateException("Unsupported plugin type: " + pluginType);
        }
        return pluginBuildService;
    }

    public Boolean onPluginMessage(TriggerPluginMessage pluginMessage) {
        PluginType pluginType = pluginMessage.getPluginType();
        Long pluginBuildID = pluginMessage.getPluginBuildID();
        BuildStatus status = pluginMessage.getStatus();
        Integer executionAttempt = pluginMessage.getExecutionAttempt();

        IPluginBuild pluginBuildService = PluginServiceParser.PLUGIN_BUILD_MAP.get(pluginType);
        if (pluginBuildService == null) {
            throw new IllegalStateException("Unsupported plugin type: " + pluginType);
        }
        if (pluginBuildID == null || pluginBuildID <= 0L) {
            throw new IllegalStateException("Invalid plugin build ID: " + pluginBuildID);
        }
        if (!isTerminalStatus(status)) {
            throw new IllegalStateException(
                "Plugin message is not terminal: pluginBuildID="
                    + pluginBuildID
                    + ", status="
                    + status);
        }

        Long jobBuildID = pluginBuildService.getJobBuildID(pluginBuildID);
        if (jobBuildID == null || jobBuildID <= 0L) {
            throw new IllegalStateException(
                "Job build not found for pluginBuildID=" + pluginBuildID);
        }

        Boolean pluginResult =
            pluginBuildService.updatePluginBuild(pluginBuildID, status, executionAttempt);
        if (!Boolean.TRUE.equals(pluginResult)) {
            throw new IllegalStateException(
                "Failed to update plugin build: pluginBuildID="
                    + pluginBuildID
                    + ", status="
                    + status);
        }

        TriggerJobMessage triggerJobMessage = new TriggerJobMessage();
        triggerJobMessage
            .setJobBuildID(jobBuildID)
            .setBuildStatus(status)
            .setExecutionAttempt(executionAttempt)
            .setMessageUUID(BusinessMessageUUID.job(jobBuildID, executionAttempt, status));
        send(KafkaConfiguration.JOB_TOPIC, triggerJobMessage);
        return true;
    }

    private TriggerStageMessage assembleTriggerStageByJobMessage(
        Long stageBuildID, BuildStatus status, Integer executionAttempt) {
        TriggerStageMessage stageMessage = new TriggerStageMessage();
        stageMessage
            .setMessageUUID(BusinessMessageUUID.stage(stageBuildID, executionAttempt, status))
            .setStageBuildID(stageBuildID)
            .setExecutionAttempt(executionAttempt)
            .setBuildStatus(status);
        return stageMessage;
    }

    private TriggerStageMessage assembleTriggerStageMessage(
        Long pipelineBuildID, BuildStatus status) {
        TriggerStageMessage stageMessage = new TriggerStageMessage();

        StageBuildDto stageBuildDto = stageBuildService.getFirstStageToRun(pipelineBuildID);
        Long stageBuildID = stageBuildDto.getStageBuildID();
        Integer executionAttempt = stageBuildDto.getExecutionAttempt();
        stageMessage
            .setMessageUUID(BusinessMessageUUID.stage(stageBuildID, executionAttempt, status))
            .setStageBuildID(stageBuildID)
            .setExecutionAttempt(executionAttempt)
            .setBuildStatus(status);
        return stageMessage;
    }

    private List<TriggerJobMessage> assembleTriggerRunnableJobMessages(
        Long stageConfigID, Long stageBuildID) {
        List<TriggerJobMessage> triggerJobMessageList = new ArrayList<>();
        List<JobBuildDto> jobBuildDtos =
            jobBuildService.getRunnableJobBuildsByStageBuildID(stageConfigID, stageBuildID);
        for (JobBuildDto jobBuildDto : jobBuildDtos) {
            TriggerJobMessage jobMessage = new TriggerJobMessage();
            Long jobBuildID = jobBuildDto.getJobBuildID();
            Integer executionAttempt = jobBuildDto.getExecutionAttempt();
            jobMessage
                .setMessageUUID(
                    BusinessMessageUUID.job(
                        jobBuildID, executionAttempt, BuildStatus.RUNNING))
                .setJobBuildID(jobBuildID)
                .setExecutionAttempt(executionAttempt)
                .setBuildStatus(BuildStatus.RUNNING);
            triggerJobMessageList.add(jobMessage);
        }
        return triggerJobMessageList;
    }

    private JobBuildDto findNextRunnableJob(
        Long stageConfigID, Long stageBuildID, Long currentJobConfigID) {
        JobRelationDto relation =
            jobRelationService.getNextJobRelation(stageConfigID, currentJobConfigID);
        while (relation != null
            && relation.getNextJobID() != null
            && relation.getNextJobID() > 0L) {
            Long nextJobConfigID = relation.getNextJobID();
            JobBuildDto candidate =
                jobBuildService.getJobBuildByJobConfigIDAndStageBuildID(
                    nextJobConfigID, stageBuildID);
            if (candidate == null) {
                return null;
            }
            if (candidate.getStatus() != BuildStatus.SUCCESS) {
                return candidate;
            }
            relation = jobRelationService.getNextJobRelation(stageConfigID, nextJobConfigID);
        }
        return null;
    }

    private void completeStageIfReady(
        Long stageConfigID, Long stageBuildID, Integer executionAttempt) {
        List<JobBuildDto> tailJobs =
            jobBuildService.getTailJobBuildsByStageBuildID(stageConfigID, stageBuildID);
        BuildStatus status = jobBuildService.calculateStageStatus(tailJobs);
        if (status != BuildStatus.SUCCESS) {
            return;
        }
        Boolean transitioned =
            stageBuildService.transitionStageBuildStatus(
                stageBuildID, BuildStatus.RUNNING, BuildStatus.SUCCESS, executionAttempt);
        if (!Boolean.TRUE.equals(transitioned)) {
            return;
        }
        TriggerStageMessage stageMessage =
            assembleTriggerStageByJobMessage(
                stageBuildID, BuildStatus.SUCCESS, executionAttempt);
        send(KafkaConfiguration.STAGE_TOPIC, stageMessage);
    }

    private void send(String topic, KafkaBusinessMessage message) {
        /*
         * 不要在业务事务内发送 Kafka 消息。enqueue() 使用 Propagation.MANDATORY，
         * 因此构建状态的变更与 Outbox 行在 MySQL 中是原子的；真正的 Kafka 发送
         * 要等事务提交之后才开始。
         */
        outboxService.enqueue(topic, message);
    }
}
