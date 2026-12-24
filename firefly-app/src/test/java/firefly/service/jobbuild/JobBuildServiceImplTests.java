package firefly.service.jobbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import firefly.bean.dto.JobBuildDto;
import firefly.bean.dto.JobRelationDto;
import firefly.constant.BuildStatus;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.service.jobbuild.impl.JobBuildServiceImpl;
import firefly.service.jobconfig.IJobRelationService;
import firefly.service.stagebuild.IStageBuildService;
import firefly.service.stageconfig.IStageConfigService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Job 构建的状态和时间怎样写入，以及 Stage 何时结束的判定规则。判定规则用的 Stage 有两条 Job Chain：
 * A1 → A2，以及只有一个 Job 的 B1；A2 和 B1 是尾 Job。
 */
@ExtendWith(MockitoExtension.class)
class JobBuildServiceImplTests {

    private static final long STAGE_CONFIG_ID = 20L;
    private static final long A1 = 61L;
    private static final long A2 = 62L;
    private static final long B1 = 63L;

    private static final long JOB_BUILD_ID = 50L;

    private static final Instant NOW = Instant.parse("2026-12-23T03:20:00.123456789Z");

    /** NOW 写进数据库时的样子：UTC，截到微秒。 */
    private static final LocalDateTime NOW_UTC = LocalDateTime.parse("2026-12-23T03:20:00.123456");

    @Mock
    private IJobBuildDao jobBuildDao;

    @Mock
    private IStageBuildService stageBuildService;

    @Mock
    private IJobRelationService jobRelationService;

    @Mock
    private IStageConfigService stageConfigService;

    @Mock
    private Clock clock;

    @InjectMocks
    private JobBuildServiceImpl jobBuildService;

    @BeforeEach
    void fixTheClock() {
        lenient().when(clock.instant()).thenReturn(NOW);
    }

    /** Job RUNNING 消息：PENDING → RUNNING，带着时钟的当前时间作为开始时间。 */
    @Test
    void startsThePendingJobWithTheCurrentTime() {
        when(jobBuildDao.startJobBuild(JOB_BUILD_ID, 0, NOW_UTC)).thenReturn(1);

        assertTrue(jobBuildService.updateJobBuildStatus(JOB_BUILD_ID, BuildStatus.RUNNING, 0));

        verify(jobBuildDao).startJobBuild(JOB_BUILD_ID, 0, NOW_UTC);
        verifyNoMoreInteractions(jobBuildDao);
    }

    /** Job 已经不是 PENDING（例如处理被中断、已经在运行），或者尝试已经过期：什么都没有改。 */
    @Test
    void returnsFalseWhenTheJobCannotStart() {
        when(jobBuildDao.startJobBuild(JOB_BUILD_ID, 0, NOW_UTC)).thenReturn(0);

        assertFalse(jobBuildService.updateJobBuildStatus(JOB_BUILD_ID, BuildStatus.RUNNING, 0));
    }

    /** Job 终态消息：RUNNING → 终态，带着时钟的当前时间作为结束时间。 */
    @ParameterizedTest
    @EnumSource(
        value = BuildStatus.class,
        names = {"SUCCESS", "FAILURE"})
    void finishesTheRunningJobWithTheCurrentTime(BuildStatus status) {
        when(jobBuildDao.finishJobBuild(JOB_BUILD_ID, status, 0, NOW_UTC)).thenReturn(1);

        assertTrue(jobBuildService.updateJobBuildStatus(JOB_BUILD_ID, status, 0));

        verify(jobBuildDao).finishJobBuild(JOB_BUILD_ID, status, 0, NOW_UTC);
        verifyNoMoreInteractions(jobBuildDao);
    }

    /** 不会有 Job PENDING 消息：Job 只在建单和重试时是 PENDING。 */
    @Test
    void rejectsSettingTheJobBackToPending() {
        IllegalArgumentException exception =
            assertThrows(
                IllegalArgumentException.class,
                () ->
                    jobBuildService.updateJobBuildStatus(
                        JOB_BUILD_ID, BuildStatus.PENDING, 0));

        assertEquals("Job build status cannot be set to PENDING: 50", exception.getMessage());
        verifyNoInteractions(jobBuildDao);
    }

    @Test
    void stageIsNotFinishedWhileAJobIsStillRunningEvenIfAnotherJobFailed() {
        Optional<BuildStatus> status =
            jobBuildService.calculateFinishedStageStatus(
                STAGE_CONFIG_ID,
                List.of(
                    job(A1, BuildStatus.FAILURE),
                    job(A2, BuildStatus.PENDING),
                    job(B1, BuildStatus.RUNNING)));

        assertEquals(Optional.empty(), status);
        verify(jobRelationService, never()).getAllTailJobRelationByStageID(any());
    }

    @Test
    void stageFailsOnceNoJobIsRunningAndOneHasFailed() {
        // A1 失败后 A2 不会再启动，一直停在 PENDING；B1 已经跑完。
        Optional<BuildStatus> status =
            jobBuildService.calculateFinishedStageStatus(
                STAGE_CONFIG_ID,
                List.of(
                    job(A1, BuildStatus.FAILURE),
                    job(A2, BuildStatus.PENDING),
                    job(B1, BuildStatus.SUCCESS)));

        assertEquals(Optional.of(BuildStatus.FAILURE), status);
    }

    @Test
    void stageSucceedsWhenEveryChainTailHasSucceeded() {
        givenTailJobs();

        Optional<BuildStatus> status =
            jobBuildService.calculateFinishedStageStatus(
                STAGE_CONFIG_ID,
                List.of(
                    job(A1, BuildStatus.SUCCESS),
                    job(A2, BuildStatus.SUCCESS),
                    job(B1, BuildStatus.SUCCESS)));

        assertEquals(Optional.of(BuildStatus.SUCCESS), status);
    }

    @Test
    void stageIsNotFinishedWhileAJobIsWaitingToStart() {
        givenTailJobs();

        // A1 刚成功，A2 的启动消息已经发出但还没处理；没有 Job 在运行，也没有 Job 失败。
        Optional<BuildStatus> status =
            jobBuildService.calculateFinishedStageStatus(
                STAGE_CONFIG_ID,
                List.of(
                    job(A1, BuildStatus.SUCCESS),
                    job(A2, BuildStatus.PENDING),
                    job(B1, BuildStatus.SUCCESS)));

        assertEquals(Optional.empty(), status);
    }

    private void givenTailJobs() {
        when(jobRelationService.getAllTailJobRelationByStageID(STAGE_CONFIG_ID))
            .thenReturn(
                List.of(
                    new JobRelationDto().setStageID(STAGE_CONFIG_ID).setJobID(A2).setNextJobID(0L),
                    new JobRelationDto()
                        .setStageID(STAGE_CONFIG_ID)
                        .setJobID(B1)
                        .setNextJobID(0L)));
    }

    private static JobBuildDto job(Long jobConfigID, BuildStatus status) {
        return new JobBuildDto()
            .setJobBuildID(jobConfigID + 1000)
            .setJobConfigID(jobConfigID)
            .setStageBuildID(10L)
            .setStatus(status)
            .setExecutionAttempt(0);
    }
}
