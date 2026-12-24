package firefly.service.pipelinebuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import firefly.bean.dto.JobConfigDto;
import firefly.bean.vo.response.PipelineRetryResponse;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.model.job.JobBuild;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.stage.StageBuild;
import firefly.service.jobbuild.impl.JobBuildServiceImpl;
import firefly.service.jobconfig.IJobConfigService;
import firefly.service.pipelinebuild.impl.PipelineBuildServiceImpl;
import firefly.service.pipelineconfig.IPipelineConfigService;
import firefly.service.pluginbuild.IPluginBuild;
import firefly.service.pluginparser.PluginServiceParser;
import firefly.service.stagebuild.IStageBuildService;
import firefly.service.stageconfig.impl.StageConfigServiceServiceImpl;
import firefly.service.trigger.TriggerCenter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class PipelineBuildRetryTests {

    private static final Instant NOW = Instant.parse("2026-12-23T03:20:00.123456789Z");

    /** NOW 写进数据库时的样子：UTC，截到微秒。 */
    private static final LocalDateTime NOW_UTC = LocalDateTime.parse("2026-12-23T03:20:00.123456");

    /** 上一轮的开始和结束时间。 */
    private static final LocalDateTime STARTED = LocalDateTime.parse("2026-12-23T03:00:00.000001");
    private static final LocalDateTime FINISHED = LocalDateTime.parse("2026-12-23T03:01:04.000002");

    @Mock
    private IPipelineBuildDao pipelineBuildDao;
    @Mock
    private IStageBuildDao stageBuildDao;
    @Mock
    private IJobBuildDao jobBuildDao;
    @Mock
    private IPluginBuild textPluginBuild;
    @Mock
    private IPluginBuild deployPluginBuild;
    @Mock
    private ApplicationEventPublisher applicationEventPublisher;
    @Mock
    private IPipelineConfigService pipelineConfig;
    @Mock
    private IStageBuildService stageBuildService;
    @Mock
    private IJobConfigService jobConfig;
    @Mock
    private StageConfigServiceServiceImpl stageConfigService;
    @Mock
    private JobBuildServiceImpl jobBuildService;
    @Mock
    private TriggerCenter triggerCenter;
    @Mock
    private Clock clock;

    @InjectMocks
    private PipelineBuildServiceImpl pipelineBuildService;

    /** PLUGIN_BUILD_MAP 是静态的，其他测试也在用，用完要放回原来的内容。 */
    private final Map<PluginType, IPluginBuild> originalPluginBuilds =
        new EnumMap<>(PluginType.class);

    @BeforeEach
    void fixTheClock() {
        lenient().when(clock.instant()).thenReturn(NOW);
    }

    @BeforeEach
    void registerPluginBuilds() {
        originalPluginBuilds.putAll(PluginServiceParser.PLUGIN_BUILD_MAP);
        PluginServiceParser.PLUGIN_BUILD_MAP.put(PluginType.TEXT, textPluginBuild);
        PluginServiceParser.PLUGIN_BUILD_MAP.put(PluginType.VOLCANO_DEPLOY, deployPluginBuild);
    }

    @AfterEach
    void restorePluginBuilds() {
        PluginServiceParser.PLUGIN_BUILD_MAP.clear();
        PluginServiceParser.PLUGIN_BUILD_MAP.putAll(originalPluginBuilds);
    }

    @Test
    void reusesBuildRecordsAndPreparesOnlyUnsuccessfulWork() {
        PipelineBuild pipeline =
            new PipelineBuild()
                .setId(1L)
                .setPipelineStatus(BuildStatus.RUNNING)
                .setExecutionAttempt(1);
        StageBuild successfulStage = stage(10L, BuildStatus.SUCCESS, 0);
        StageBuild failedStage = stage(11L, BuildStatus.FAILURE, 0);
        StageBuild pendingStage = stage(12L, BuildStatus.PENDING, 0);
        JobBuild successfulJob = job(101L, 11L, BuildStatus.SUCCESS, 0);
        JobBuild failedJob = job(102L, 11L, BuildStatus.FAILURE, 0);
        JobBuild pendingJob = job(103L, 12L, BuildStatus.PENDING, 0);

        when(pipelineBuildDao.claimRetry(
            eq(1L), eq(BuildStatus.FAILURE), eq(BuildStatus.RUNNING), any(LocalDateTime.class)))
            .thenReturn(1);
        when(pipelineBuildDao.findById(1L)).thenReturn(Optional.of(pipeline));
        when(stageBuildDao.getStageBuildByPipelineBuildID(1L))
            .thenReturn(List.of(successfulStage, failedStage, pendingStage));
        when(jobBuildDao.getJobBuildsByStageBuildID(11L))
            .thenReturn(List.of(successfulJob, failedJob));
        when(jobBuildDao.getJobBuildsByStageBuildID(12L)).thenReturn(List.of(pendingJob));
        when(jobConfig.getJobConfigByID(202L)).thenReturn(jobConfig(PluginType.VOLCANO_DEPLOY));
        when(jobConfig.getJobConfigByID(203L)).thenReturn(jobConfig(PluginType.TEXT));

        PipelineRetryResponse response = pipelineBuildService.retryPipeline(1L);

        assertEquals(1L, response.getPipelineBuildID());
        assertEquals(1, response.getExecutionAttempt());
        assertEquals(BuildStatus.SUCCESS, successfulStage.getStageStatus());
        assertEquals(0, successfulStage.getExecutionAttempt());
        assertEquals(BuildStatus.PENDING, failedStage.getStageStatus());
        assertEquals(1, failedStage.getExecutionAttempt());
        assertEquals(BuildStatus.PENDING, pendingStage.getStageStatus());
        assertEquals(1, pendingStage.getExecutionAttempt());
        assertEquals(BuildStatus.SUCCESS, successfulJob.getJobStatus());
        assertEquals(0, successfulJob.getExecutionAttempt());
        assertEquals(BuildStatus.PENDING, failedJob.getJobStatus());
        assertEquals(1, failedJob.getExecutionAttempt());
        assertEquals(BuildStatus.PENDING, pendingJob.getJobStatus());
        assertEquals(1, pendingJob.getExecutionAttempt());

        // 每个没有成功的 Job 交给它自己的 Plugin 准备；已经成功的那个（101）没有人碰。
        verify(deployPluginBuild).prepareRetry(102L, 1);
        verify(textPluginBuild).prepareRetry(103L, 1);
        verifyNoMoreInteractions(deployPluginBuild, textPluginBuild);

        ArgumentCaptor<PipelineRetryPreparedEvent> eventCaptor =
            ArgumentCaptor.forClass(PipelineRetryPreparedEvent.class);
        verify(applicationEventPublisher).publishEvent(eventCaptor.capture());
        assertEquals(11L, eventCaptor.getValue().stageBuildID());
        assertEquals(1, eventCaptor.getValue().executionAttempt());
    }

    /**
     * 新的一轮从认领的这一刻开始：认领带着时钟的当前时间。重置的 Stage 和 Job 清掉上一轮的开始、结束时间，
     * 包括从来没有开始过的那个；已经成功的保留它们的时间。
     */
    @Test
    void startsTheNewAttemptAtTheClaimAndClearsTheTimesOfResetWorkOnly() {
        PipelineBuild pipeline =
            new PipelineBuild()
                .setId(1L)
                .setPipelineStatus(BuildStatus.RUNNING)
                .setExecutionAttempt(1)
                .setStartedAt(NOW_UTC);
        StageBuild successfulStage = stage(10L, BuildStatus.SUCCESS, 0);
        StageBuild failedStage = stage(11L, BuildStatus.FAILURE, 0);
        JobBuild successfulJob = job(101L, 11L, BuildStatus.SUCCESS, 0);
        JobBuild failedJob = job(102L, 11L, BuildStatus.FAILURE, 0);
        JobBuild pendingJob = job(103L, 11L, BuildStatus.PENDING, 0);
        successfulStage.setStartedAt(STARTED).setFinishedAt(FINISHED);
        failedStage.setStartedAt(STARTED).setFinishedAt(FINISHED);
        successfulJob.setStartedAt(STARTED).setFinishedAt(FINISHED);
        failedJob.setStartedAt(STARTED).setFinishedAt(FINISHED);

        when(pipelineBuildDao.claimRetry(1L, BuildStatus.FAILURE, BuildStatus.RUNNING, NOW_UTC))
            .thenReturn(1);
        when(pipelineBuildDao.findById(1L)).thenReturn(Optional.of(pipeline));
        when(stageBuildDao.getStageBuildByPipelineBuildID(1L))
            .thenReturn(List.of(successfulStage, failedStage));
        when(jobBuildDao.getJobBuildsByStageBuildID(11L))
            .thenReturn(List.of(successfulJob, failedJob, pendingJob));
        when(jobConfig.getJobConfigByID(202L)).thenReturn(jobConfig(PluginType.VOLCANO_DEPLOY));
        when(jobConfig.getJobConfigByID(203L)).thenReturn(jobConfig(PluginType.TEXT));

        pipelineBuildService.retryPipeline(1L);

        verify(pipelineBuildDao).claimRetry(1L, BuildStatus.FAILURE, BuildStatus.RUNNING, NOW_UTC);
        assertEquals(STARTED, successfulStage.getStartedAt());
        assertEquals(FINISHED, successfulStage.getFinishedAt());
        assertNull(failedStage.getStartedAt());
        assertNull(failedStage.getFinishedAt());
        assertEquals(STARTED, successfulJob.getStartedAt());
        assertEquals(FINISHED, successfulJob.getFinishedAt());
        for (JobBuild reset : List.of(failedJob, pendingJob)) {
            assertNull(reset.getStartedAt(), reset.toString());
            assertNull(reset.getFinishedAt(), reset.toString());
        }
        // 时间随实体一起写回去。
        verify(stageBuildDao).saveAll(List.of(successfulStage, failedStage));
        verify(jobBuildDao).saveAll(List.of(successfulJob, failedJob, pendingJob));
    }

    /** Plugin 拒绝准备时整个重试失败，事务随异常回滚，不会发出任何消息。 */
    @Test
    void failsWhenAPluginCannotPrepareTheRetry() {
        PipelineBuild pipeline =
            new PipelineBuild()
                .setId(1L)
                .setPipelineStatus(BuildStatus.RUNNING)
                .setExecutionAttempt(1);
        when(pipelineBuildDao.claimRetry(
            eq(1L), eq(BuildStatus.FAILURE), eq(BuildStatus.RUNNING), any(LocalDateTime.class)))
            .thenReturn(1);
        when(pipelineBuildDao.findById(1L)).thenReturn(Optional.of(pipeline));
        when(stageBuildDao.getStageBuildByPipelineBuildID(1L))
            .thenReturn(List.of(stage(11L, BuildStatus.FAILURE, 0)));
        when(jobBuildDao.getJobBuildsByStageBuildID(11L))
            .thenReturn(List.of(job(102L, 11L, BuildStatus.FAILURE, 0)));
        when(jobConfig.getJobConfigByID(202L)).thenReturn(jobConfig(PluginType.VOLCANO_DEPLOY));
        doThrow(new IllegalStateException("The previous deployment is not finished"))
            .when(deployPluginBuild)
            .prepareRetry(102L, 1);

        assertThrows(
            IllegalStateException.class, () -> pipelineBuildService.retryPipeline(1L));

        verify(applicationEventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void rejectsRetryWhenAtomicClaimDoesNotWin() {
        when(pipelineBuildDao.claimRetry(
            eq(1L), eq(BuildStatus.FAILURE), eq(BuildStatus.RUNNING), any(LocalDateTime.class)))
            .thenReturn(0);

        assertThrows(
            PipelineRetryNotAllowedException.class,
            () -> pipelineBuildService.retryPipeline(1L));

        verify(pipelineBuildDao, never()).findById(1L);
        verify(applicationEventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.any());
    }

    private StageBuild stage(Long id, BuildStatus status, Integer executionAttempt) {
        return new StageBuild()
            .setId(id)
            .setPipelineBuildID(1L)
            .setStageID(id + 100L)
            .setStageStatus(status)
            .setExecutionAttempt(executionAttempt);
    }

    private JobBuild job(Long id, Long stageBuildID, BuildStatus status, Integer executionAttempt) {
        return new JobBuild()
            .setId(id)
            .setStageBuildID(stageBuildID)
            .setJobID(id + 100L)
            .setJobStatus(status)
            .setExecutionAttempt(executionAttempt);
    }

    private static JobConfigDto jobConfig(PluginType pluginType) {
        JobConfigDto jobConfig = new JobConfigDto();
        jobConfig.setPluginType(pluginType);
        return jobConfig;
    }
}
