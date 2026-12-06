package firefly.service.messagecenter;

import static firefly.constant.KafkaConfiguration.JOB_TOPIC;
import static firefly.constant.KafkaConfiguration.PIPELINE_TOPIC;
import static firefly.constant.KafkaConfiguration.PLUGIN_TOPIC;
import static firefly.constant.KafkaConfiguration.STAGE_TOPIC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import firefly.bean.dto.JobBuildDto;
import firefly.bean.dto.JobConfigDto;
import firefly.bean.dto.JobRelationDto;
import firefly.bean.dto.StageBuildDto;
import firefly.bean.dto.StageConfigDto;
import firefly.bean.dto.message.TriggerJobMessage;
import firefly.bean.dto.message.TriggerPipelineMessage;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.bean.dto.message.TriggerStageMessage;
import firefly.constant.BuildStatus;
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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class MessageCenterTests {

    @Mock
    private IPipelineBuildService pipelineBuildService;

    @Mock
    private IPipelineConfigService pipelineConfigService;

    @Mock
    private IStageConfigService stageConfigService;

    @Mock
    private IStageBuildService stageBuildService;

    @Mock
    private IJobBuildService jobBuildService;

    @Mock
    private IJobConfigService jobConfigService;

    @Mock
    private IJobRelationService jobRelationService;

    @Mock
    private OutboxService outboxService;

    @Mock
    private IPluginBuild pluginBuildService;

    @InjectMocks
    private MessageCenter messageCenter;

    private IPluginBuild previousTextPluginBuildService;

    @BeforeEach
    void registerPluginBuildService() {
        previousTextPluginBuildService =
            PluginServiceParser.PLUGIN_BUILD_MAP.put(PluginType.TEXT, pluginBuildService);
    }

    @AfterEach
    void restorePluginBuildService() {
        if (previousTextPluginBuildService == null) {
            PluginServiceParser.PLUGIN_BUILD_MAP.remove(PluginType.TEXT);
        } else {
            PluginServiceParser.PLUGIN_BUILD_MAP.put(
                PluginType.TEXT, previousTextPluginBuildService);
        }
    }

    @Test
    void propagatesStageFailureToPipeline() {
        StageBuildDto stageBuild =
            new StageBuildDto()
                .setStageBuildID(10L)
                .setStageConfigID(20L)
                .setPipelineBuildID(30L)
                .setStatus(BuildStatus.RUNNING);
        StageConfigDto stageConfig = new StageConfigDto().setId(20L).setPipelineID(40L);
        TriggerStageMessage message =
            new TriggerStageMessage()
                .setMessageUUID("stage-failure")
                .setStageBuildID(10L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.FAILURE);

        when(stageBuildService.getStageBuildByID(10L)).thenReturn(stageBuild);
        when(stageBuildService.updateStageBuildStatusByID(BuildStatus.FAILURE, 10L, 0))
            .thenReturn(true);
        when(stageConfigService.getStageConfigByID(20L)).thenReturn(stageConfig);

        messageCenter.onStageMessage(message);

        ArgumentCaptor<TriggerPipelineMessage> captor =
            ArgumentCaptor.forClass(TriggerPipelineMessage.class);
        verify(outboxService).enqueue(eq(PIPELINE_TOPIC), captor.capture());
        assertEquals(BuildStatus.FAILURE, captor.getValue().getBuildStatus());
        assertEquals(30L, captor.getValue().getPipelineBuildID());
        assertEquals(
            BusinessMessageUUID.pipeline(30L, 0, BuildStatus.FAILURE),
            captor.getValue().getMessageUUID());
    }

    @Test
    void triggersNextOrderedStageInTheSamePipelineBuild() {
        StageBuildDto currentStageBuild =
            new StageBuildDto()
                .setStageBuildID(10L)
                .setStageConfigID(20L)
                .setPipelineBuildID(30L)
                .setStatus(BuildStatus.RUNNING);
        StageBuildDto nextStageBuild =
            new StageBuildDto()
                .setStageBuildID(11L)
                .setStageConfigID(21L)
                .setPipelineBuildID(30L)
                .setStatus(BuildStatus.PENDING);
        StageConfigDto currentStage =
            new StageConfigDto().setId(20L).setPipelineID(40L).setStageOrder(0);
        StageConfigDto nextStage =
            new StageConfigDto().setId(21L).setPipelineID(40L).setStageOrder(1);
        TriggerStageMessage message =
            new TriggerStageMessage()
                .setMessageUUID("stage-success")
                .setStageBuildID(10L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.SUCCESS);

        when(stageBuildService.getStageBuildByID(10L)).thenReturn(currentStageBuild);
        when(stageBuildService.updateStageBuildStatusByID(BuildStatus.SUCCESS, 10L, 0))
            .thenReturn(true);
        when(stageConfigService.getStageConfigByID(20L)).thenReturn(currentStage);
        when(stageConfigService.getStageConfigsByPipelineID(40L))
            .thenReturn(List.of(currentStage, nextStage));
        when(stageBuildService.getStageBuildByStageConfigIDAndPipelineBuildID(21L, 30L))
            .thenReturn(nextStageBuild);

        messageCenter.onStageMessage(message);

        ArgumentCaptor<TriggerStageMessage> captor =
            ArgumentCaptor.forClass(TriggerStageMessage.class);
        verify(outboxService).enqueue(eq(STAGE_TOPIC), captor.capture());
        assertEquals(11L, captor.getValue().getStageBuildID());
        assertEquals(BuildStatus.RUNNING, captor.getValue().getBuildStatus());
        assertEquals(
            BusinessMessageUUID.stage(11L, 0, BuildStatus.RUNNING),
            captor.getValue().getMessageUUID());
    }

    @Test
    void publishesStageSuccessOnlyWhenAtomicTransitionWins() {
        TriggerJobMessage message = prepareTailJobSuccess();
        when(stageBuildService.transitionStageBuildStatus(
            10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0))
            .thenReturn(true);

        messageCenter.onJobMessage(message);

        var terminalOrder = inOrder(stageBuildService, jobBuildService);
        terminalOrder.verify(stageBuildService).lockStageBuild(10L, 0);
        terminalOrder.verify(jobBuildService).updateJobBuildStatus(50L, BuildStatus.SUCCESS, 0);

        ArgumentCaptor<TriggerStageMessage> captor =
            ArgumentCaptor.forClass(TriggerStageMessage.class);
        verify(outboxService).enqueue(eq(STAGE_TOPIC), captor.capture());
        assertEquals(10L, captor.getValue().getStageBuildID());
        assertEquals(BuildStatus.SUCCESS, captor.getValue().getBuildStatus());
        assertEquals(
            BusinessMessageUUID.stage(10L, 0, BuildStatus.SUCCESS),
            captor.getValue().getMessageUUID());
    }

    @Test
    void doesNotPublishStageSuccessWhenAnotherThreadWonAtomicTransition() {
        TriggerJobMessage message = prepareTailJobSuccess();
        when(stageBuildService.transitionStageBuildStatus(
            10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0))
            .thenReturn(false);

        messageCenter.onJobMessage(message);

        verify(outboxService, never())
            .enqueue(
                eq(STAGE_TOPIC),
                org.mockito.ArgumentMatchers.any(TriggerStageMessage.class));
    }

    @Test
    void propagatesPluginSuccessToJob() {
        assertPluginTerminalStatusPropagates(BuildStatus.SUCCESS);
    }

    @Test
    void propagatesPluginFailureToJob() {
        assertPluginTerminalStatusPropagates(BuildStatus.FAILURE);
    }

    @Test
    void doesNotPublishJobMessageWhenPluginUpdateFails() {
        TriggerPluginMessage message = pluginMessage(BuildStatus.FAILURE);
        when(pluginBuildService.getJobBuildID(70L)).thenReturn(50L);
        when(pluginBuildService.updatePluginBuild(70L, BuildStatus.FAILURE, 0)).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> messageCenter.onPluginMessage(message));

        verify(outboxService, never()).enqueue(eq(JOB_TOPIC), any());
    }

    @Test
    void doesNotUpdatePluginOrPublishJobWhenJobMappingIsMissing() {
        TriggerPluginMessage message = pluginMessage(BuildStatus.FAILURE);
        when(pluginBuildService.getJobBuildID(70L)).thenReturn(-1L);

        assertThrows(IllegalStateException.class, () -> messageCenter.onPluginMessage(message));

        verify(pluginBuildService, never())
            .updatePluginBuild(eq(70L), eq(BuildStatus.FAILURE), eq(0));
        verify(outboxService, never()).enqueue(eq(JOB_TOPIC), any());
    }

    @Test
    void rejectsNonTerminalPluginMessageWithoutPublishingJob() {
        TriggerPluginMessage message = pluginMessage(BuildStatus.RUNNING);

        assertThrows(IllegalStateException.class, () -> messageCenter.onPluginMessage(message));

        verify(pluginBuildService, never()).getJobBuildID(70L);
        verify(pluginBuildService, never())
            .updatePluginBuild(eq(70L), eq(BuildStatus.RUNNING), eq(0));
        verify(outboxService, never()).enqueue(eq(JOB_TOPIC), any());
    }

    @Test
    void propagatesJobFailureToStageWhenJobUpdateSucceeds() {
        JobBuildDto jobBuild =
            new JobBuildDto()
                .setJobBuildID(50L)
                .setJobConfigID(60L)
                .setStageBuildID(10L)
                .setStatus(BuildStatus.RUNNING);
        StageBuildDto stageBuild =
            new StageBuildDto()
                .setStageBuildID(10L)
                .setStageConfigID(20L)
                .setPipelineBuildID(30L)
                .setStatus(BuildStatus.RUNNING);
        TriggerJobMessage message =
            new TriggerJobMessage()
                .setMessageUUID("job-failure")
                .setJobBuildID(50L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.FAILURE);
        List<JobBuildDto> jobBuilds = List.of(jobBuild(BuildStatus.FAILURE, 0));
        when(jobBuildService.getJobBuildByID(50L)).thenReturn(jobBuild);
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.FAILURE, 0)).thenReturn(true);
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(stageBuild);
        when(jobBuildService.getJobBuildsForUpdate(10L)).thenReturn(jobBuilds);
        when(jobBuildService.calculateFinishedStageStatus(20L, jobBuilds))
            .thenReturn(Optional.of(BuildStatus.FAILURE));
        when(stageBuildService.transitionStageBuildStatus(
            10L, BuildStatus.RUNNING, BuildStatus.FAILURE, 0))
            .thenReturn(true);

        messageCenter.onJobMessage(message);

        ArgumentCaptor<TriggerStageMessage> captor =
            ArgumentCaptor.forClass(TriggerStageMessage.class);
        verify(outboxService).enqueue(eq(STAGE_TOPIC), captor.capture());
        assertEquals(10L, captor.getValue().getStageBuildID());
        assertEquals(BuildStatus.FAILURE, captor.getValue().getBuildStatus());
        assertEquals(
            BusinessMessageUUID.stage(10L, 0, BuildStatus.FAILURE),
            captor.getValue().getMessageUUID());
    }

    @Test
    void keepsStageRunningAfterAJobFailsWhileAnotherJobIsStillRunning() {
        List<JobBuildDto> jobBuilds =
            List.of(jobBuild(BuildStatus.FAILURE, 0), siblingJobBuild(BuildStatus.RUNNING));
        when(jobBuildService.getJobBuildByID(50L)).thenReturn(jobBuild(BuildStatus.RUNNING, 0));
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.FAILURE, 0)).thenReturn(true);
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(runningStageBuild());
        when(jobBuildService.getJobBuildsForUpdate(10L)).thenReturn(jobBuilds);
        // 还有 Job 在运行，Stage 还没有结束。
        when(jobBuildService.calculateFinishedStageStatus(20L, jobBuilds))
            .thenReturn(Optional.empty());

        messageCenter.onJobMessage(jobTerminalMessage(BuildStatus.FAILURE));

        verify(stageBuildService, never()).transitionStageBuildStatus(any(), any(), any(), any());
        verify(outboxService, never()).enqueue(any(), any());
    }

    @Test
    void failsStageWhenTheLastRunningJobSucceedsAfterAnotherJobFailed() {
        // 这个 Job 成功了，但同一个 Stage 里的另一个 Job 之前已经失败。
        List<JobBuildDto> jobBuilds =
            List.of(jobBuild(BuildStatus.SUCCESS, 0), siblingJobBuild(BuildStatus.FAILURE));
        when(jobBuildService.getJobBuildByID(50L)).thenReturn(jobBuild(BuildStatus.RUNNING, 0));
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.SUCCESS, 0)).thenReturn(true);
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(runningStageBuild());
        when(jobBuildService.getJobBuildsForUpdate(10L)).thenReturn(jobBuilds);
        when(jobBuildService.calculateFinishedStageStatus(20L, jobBuilds))
            .thenReturn(Optional.of(BuildStatus.FAILURE));
        when(stageBuildService.transitionStageBuildStatus(
            10L, BuildStatus.RUNNING, BuildStatus.FAILURE, 0))
            .thenReturn(true);

        messageCenter.onJobMessage(jobTerminalMessage(BuildStatus.SUCCESS));

        // 失败之后不再启动这条 Job Chain 的下一个 Job。
        verify(jobRelationService, never()).getNextJobRelation(any(), any());
        verify(outboxService, never()).enqueue(eq(JOB_TOPIC), any());
        ArgumentCaptor<TriggerStageMessage> captor =
            ArgumentCaptor.forClass(TriggerStageMessage.class);
        verify(outboxService).enqueue(eq(STAGE_TOPIC), captor.capture());
        assertEquals(BuildStatus.FAILURE, captor.getValue().getBuildStatus());
        assertEquals(
            BusinessMessageUUID.stage(10L, 0, BuildStatus.FAILURE),
            captor.getValue().getMessageUUID());
    }

    @Test
    void startsTheNextJobOfTheChainWhenNoJobHasFailed() {
        JobBuildDto nextJobBuild =
            new JobBuildDto()
                .setJobBuildID(51L)
                .setJobConfigID(61L)
                .setStageBuildID(10L)
                .setStatus(BuildStatus.PENDING)
                .setExecutionAttempt(0);
        when(jobBuildService.getJobBuildByID(50L)).thenReturn(jobBuild(BuildStatus.RUNNING, 0));
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.SUCCESS, 0)).thenReturn(true);
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(runningStageBuild());
        when(jobBuildService.getJobBuildsForUpdate(10L))
            .thenReturn(List.of(jobBuild(BuildStatus.SUCCESS, 0), nextJobBuild));
        when(jobRelationService.getNextJobRelation(20L, 60L))
            .thenReturn(new JobRelationDto().setStageID(20L).setJobID(60L).setNextJobID(61L));
        when(jobBuildService.getJobBuildByJobConfigIDAndStageBuildID(61L, 10L))
            .thenReturn(nextJobBuild);

        messageCenter.onJobMessage(jobTerminalMessage(BuildStatus.SUCCESS));

        ArgumentCaptor<TriggerJobMessage> captor = ArgumentCaptor.forClass(TriggerJobMessage.class);
        verify(outboxService).enqueue(eq(JOB_TOPIC), captor.capture());
        assertEquals(51L, captor.getValue().getJobBuildID());
        assertEquals(BuildStatus.RUNNING, captor.getValue().getBuildStatus());
        assertEquals(
            BusinessMessageUUID.job(51L, 0, BuildStatus.RUNNING),
            captor.getValue().getMessageUUID());
        verify(jobBuildService, never()).calculateFinishedStageStatus(any(), any());
        verify(outboxService, never()).enqueue(eq(STAGE_TOPIC), any());
    }

    @Test
    void doesNotChangeStageWhenJobUpdateFails() {
        JobBuildDto jobBuild =
            new JobBuildDto()
                .setJobBuildID(50L)
                .setJobConfigID(60L)
                .setStageBuildID(10L)
                .setStatus(BuildStatus.RUNNING);
        TriggerJobMessage message =
            new TriggerJobMessage()
                .setMessageUUID("job-failure")
                .setJobBuildID(50L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.FAILURE);
        when(jobBuildService.getJobBuildByID(50L)).thenReturn(jobBuild);
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.FAILURE, 0)).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> messageCenter.onJobMessage(message));

        verify(stageBuildService).lockStageBuild(10L, 0);
        verify(stageBuildService, never())
            .transitionStageBuildStatus(
                eq(10L), eq(BuildStatus.RUNNING), eq(BuildStatus.FAILURE), eq(0));
        verify(outboxService, never()).enqueue(eq(STAGE_TOPIC), any());
    }

    @Test
    void doesNotChangePipelineWhenStageUpdateFails() {
        StageBuildDto stageBuild =
            new StageBuildDto()
                .setStageBuildID(10L)
                .setStageConfigID(20L)
                .setPipelineBuildID(30L)
                .setStatus(BuildStatus.RUNNING);
        TriggerStageMessage message =
            new TriggerStageMessage()
                .setMessageUUID("stage-failure")
                .setStageBuildID(10L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.FAILURE);
        when(stageBuildService.getStageBuildByID(10L)).thenReturn(stageBuild);
        when(stageBuildService.updateStageBuildStatusByID(BuildStatus.FAILURE, 10L, 0))
            .thenReturn(false);

        assertThrows(IllegalStateException.class, () -> messageCenter.onStageMessage(message));

        verify(stageConfigService, never()).getStageConfigByID(20L);
        verify(outboxService, never()).enqueue(eq(PIPELINE_TOPIC), any());
    }

    @Test
    void rejectsPipelineMessageWhenPipelineUpdateFails() {
        TriggerPipelineMessage message =
            new TriggerPipelineMessage()
                .setMessageUUID("pipeline-failure")
                .setPipelineBuildID(30L)
                .setPipelineID(40L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.FAILURE);
        when(pipelineBuildService.updatePipelineBuildStatus(30L, BuildStatus.FAILURE, 0))
            .thenReturn(false);

        assertThrows(IllegalStateException.class, () -> messageCenter.onPipelineMessage(message));
    }

    @Test
    void startJobMarksJobAndPluginRunningWithoutRunningThePlugin() {
        TriggerJobMessage message = jobRunningMessage();
        when(jobBuildService.getJobBuildByID(50L))
            .thenReturn(jobBuild(BuildStatus.PENDING, 0));
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(runningStageBuild());
        when(jobBuildService.getJobBuildsForUpdate(10L))
            .thenReturn(
                List.of(jobBuild(BuildStatus.PENDING, 0), siblingJobBuild(BuildStatus.RUNNING)));
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.RUNNING, 0)).thenReturn(true);
        stubTextJobConfig();

        Optional<PluginExecution> execution = messageCenter.startJob(message);

        assertEquals(Optional.of(new PluginExecution(PluginType.TEXT, 70L, 50L, 0)), execution);
        // 先锁住 Stage 行，再改 Job 状态，和处理 Job 终态结果时的加锁顺序一致。
        var startOrder = inOrder(stageBuildService, jobBuildService);
        startOrder.verify(stageBuildService).lockStageBuild(10L, 0);
        startOrder.verify(jobBuildService).updateJobBuildStatus(50L, BuildStatus.RUNNING, 0);
        verify(pluginBuildService).startPluginBuild(70L, 0);
        verify(outboxService, never()).enqueue(any(), any());
    }

    @Test
    void startJobDoesNotStartAJobWhenAnotherJobOfTheStageHasFailed() {
        when(jobBuildService.getJobBuildByID(50L))
            .thenReturn(jobBuild(BuildStatus.PENDING, 0));
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(runningStageBuild());
        when(jobBuildService.getJobBuildsForUpdate(10L))
            .thenReturn(
                List.of(jobBuild(BuildStatus.PENDING, 0), siblingJobBuild(BuildStatus.FAILURE)));

        Optional<PluginExecution> execution = messageCenter.startJob(jobRunningMessage());

        assertEquals(Optional.empty(), execution);
        verify(jobBuildService, never()).updateJobBuildStatus(any(), any(), any());
        verify(pluginBuildService, never()).startPluginBuild(any(), any());
    }

    @Test
    void startJobDoesNotStartAJobWhenTheStageHasAlreadyFailed() {
        when(jobBuildService.getJobBuildByID(50L))
            .thenReturn(jobBuild(BuildStatus.PENDING, 0));
        when(stageBuildService.lockStageBuild(10L, 0))
            .thenReturn(runningStageBuild().setStatus(BuildStatus.FAILURE));

        Optional<PluginExecution> execution = messageCenter.startJob(jobRunningMessage());

        assertEquals(Optional.empty(), execution);
        verify(jobBuildService, never()).updateJobBuildStatus(any(), any(), any());
        verify(pluginBuildService, never()).startPluginBuild(any(), any());
    }

    @Test
    void startJobRunsThePluginAgainWhenThisAttemptIsAlreadyRunning() {
        TriggerJobMessage message = jobRunningMessage();
        when(jobBuildService.getJobBuildByID(50L))
            .thenReturn(jobBuild(BuildStatus.RUNNING, 0));
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.RUNNING, 0)).thenReturn(false);
        stubTextJobConfig();

        Optional<PluginExecution> execution = messageCenter.startJob(message);

        assertEquals(Optional.of(new PluginExecution(PluginType.TEXT, 70L, 50L, 0)), execution);
        verify(pluginBuildService).startPluginBuild(70L, 0);
        // 已经在运行的 Job 必须跑完，Stage 才能结束：即使别的 Job 已经失败也要接着运行，
        // 所以这里不看其他 Job 的状态。
        verify(stageBuildService).lockStageBuild(10L, 0);
        verify(jobBuildService, never()).getJobBuildsForUpdate(any());
    }

    @Test
    void startJobRejectsAJobThatCannotStart() {
        TriggerJobMessage message = jobRunningMessage();
        when(jobBuildService.getJobBuildByID(50L))
            .thenReturn(jobBuild(BuildStatus.SUCCESS, 0));
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(runningStageBuild());
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.RUNNING, 0)).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> messageCenter.startJob(message));

        verify(pluginBuildService, never()).startPluginBuild(any(), any());
    }

    @Test
    void startJobRejectsARunningJobFromAnotherAttempt() {
        TriggerJobMessage message = jobRunningMessage();
        when(jobBuildService.getJobBuildByID(50L))
            .thenReturn(jobBuild(BuildStatus.RUNNING, 1));
        // Pipeline 重试之后 Stage 已经进入下一轮，按旧的轮次锁不到 Stage 行。
        when(stageBuildService.lockStageBuild(10L, 0))
            .thenThrow(new IllegalStateException("stale executionAttempt"));

        assertThrows(IllegalStateException.class, () -> messageCenter.startJob(message));

        verify(jobBuildService, never()).updateJobBuildStatus(any(), any(), any());
        verify(pluginBuildService, never()).startPluginBuild(any(), any());
    }

    @Test
    void onJobMessageLeavesRunningMessagesToStartJob() {
        TriggerJobMessage message = jobRunningMessage();

        assertThrows(IllegalArgumentException.class, () -> messageCenter.onJobMessage(message));

        verify(jobBuildService, never()).updateJobBuildStatus(any(), any(), any());
    }

    @Test
    void onPluginExecutedEnqueuesThePluginResult() {
        TriggerPluginMessage result = pluginMessage(BuildStatus.FAILURE);
        when(pluginBuildService.triggerPluginBuild(70L, BuildStatus.FAILURE, 0)).thenReturn(result);

        messageCenter.onPluginExecuted(
            new PluginExecution(PluginType.TEXT, 70L, 50L, 0), BuildStatus.FAILURE);

        verify(outboxService).enqueue(PLUGIN_TOPIC, result);
    }

    @Test
    void onPluginExecutedRejectsANonTerminalResult() {
        PluginExecution execution = new PluginExecution(PluginType.TEXT, 70L, 50L, 0);

        assertThrows(
            IllegalArgumentException.class,
            () -> messageCenter.onPluginExecuted(execution, BuildStatus.RUNNING));

        verify(outboxService, never()).enqueue(any(), any());
    }

    private TriggerJobMessage jobRunningMessage() {
        return new TriggerJobMessage()
            .setMessageUUID("job-running")
            .setJobBuildID(50L)
            .setExecutionAttempt(0)
            .setBuildStatus(BuildStatus.RUNNING);
    }

    private JobBuildDto jobBuild(BuildStatus status, Integer executionAttempt) {
        return new JobBuildDto()
            .setJobBuildID(50L)
            .setJobConfigID(60L)
            .setStageBuildID(10L)
            .setStatus(status)
            .setExecutionAttempt(executionAttempt);
    }

    /** 同一个 Stage 里另一条 Job Chain 上的 Job。 */
    private JobBuildDto siblingJobBuild(BuildStatus status) {
        return new JobBuildDto()
            .setJobBuildID(52L)
            .setJobConfigID(62L)
            .setStageBuildID(10L)
            .setStatus(status)
            .setExecutionAttempt(0);
    }

    private StageBuildDto runningStageBuild() {
        return new StageBuildDto()
            .setStageBuildID(10L)
            .setStageConfigID(20L)
            .setPipelineBuildID(30L)
            .setStatus(BuildStatus.RUNNING);
    }

    private TriggerJobMessage jobTerminalMessage(BuildStatus status) {
        return new TriggerJobMessage()
            .setMessageUUID(BusinessMessageUUID.job(50L, 0, status))
            .setJobBuildID(50L)
            .setExecutionAttempt(0)
            .setBuildStatus(status);
    }

    private void stubTextJobConfig() {
        JobConfigDto jobConfig = new JobConfigDto();
        jobConfig.setId(60L);
        jobConfig.setPluginType(PluginType.TEXT);
        when(jobConfigService.getJobConfigByID(60L)).thenReturn(jobConfig);
        when(pluginBuildService.getPluginBuildIDByJobBuildID(50L)).thenReturn(70L);
    }

    private void assertPluginTerminalStatusPropagates(BuildStatus status) {
        TriggerPluginMessage message = pluginMessage(status);
        when(pluginBuildService.getJobBuildID(70L)).thenReturn(50L);
        when(pluginBuildService.updatePluginBuild(70L, status, 0)).thenReturn(true);

        messageCenter.onPluginMessage(message);

        ArgumentCaptor<TriggerJobMessage> captor = ArgumentCaptor.forClass(TriggerJobMessage.class);
        verify(outboxService).enqueue(eq(JOB_TOPIC), captor.capture());
        assertEquals(50L, captor.getValue().getJobBuildID());
        assertEquals(status, captor.getValue().getBuildStatus());
        assertEquals(BusinessMessageUUID.job(50L, 0, status), captor.getValue().getMessageUUID());
    }

    private TriggerPluginMessage pluginMessage(BuildStatus status) {
        return new TriggerPluginMessage()
            .setMessageUUID(BusinessMessageUUID.plugin(PluginType.TEXT, 70L, 0, status))
            .setPluginType(PluginType.TEXT)
            .setPluginBuildID(70L)
            .setExecutionAttempt(0)
            .setStatus(status);
    }

    private TriggerJobMessage prepareTailJobSuccess() {
        JobBuildDto jobBuild =
            new JobBuildDto()
                .setJobBuildID(50L)
                .setJobConfigID(60L)
                .setStageBuildID(10L)
                .setStatus(BuildStatus.RUNNING);
        StageBuildDto stageBuild =
            new StageBuildDto()
                .setStageBuildID(10L)
                .setStageConfigID(20L)
                .setPipelineBuildID(30L)
                .setStatus(BuildStatus.RUNNING);
        JobRelationDto tailRelation =
            new JobRelationDto().setStageID(20L).setJobID(60L).setNextJobID(0L);
        List<JobBuildDto> jobBuilds =
            List.of(
                new JobBuildDto()
                    .setJobBuildID(50L)
                    .setJobConfigID(60L)
                    .setStageBuildID(10L)
                    .setStatus(BuildStatus.SUCCESS));

        when(jobBuildService.getJobBuildByID(50L)).thenReturn(jobBuild);
        when(jobBuildService.updateJobBuildStatus(50L, BuildStatus.SUCCESS, 0)).thenReturn(true);
        when(stageBuildService.lockStageBuild(10L, 0)).thenReturn(stageBuild);
        when(jobRelationService.getNextJobRelation(20L, 60L)).thenReturn(tailRelation);
        when(jobBuildService.getJobBuildsForUpdate(10L)).thenReturn(jobBuilds);
        when(jobBuildService.calculateFinishedStageStatus(20L, jobBuilds))
            .thenReturn(Optional.of(BuildStatus.SUCCESS));

        return new TriggerJobMessage()
            .setMessageUUID("tail-job-success")
            .setJobBuildID(50L)
            .setExecutionAttempt(0)
            .setBuildStatus(BuildStatus.SUCCESS);
    }
}
