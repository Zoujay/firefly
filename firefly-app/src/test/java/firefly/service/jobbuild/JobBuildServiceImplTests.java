package firefly.service.jobbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import firefly.bean.dto.JobBuildDto;
import firefly.bean.dto.JobRelationDto;
import firefly.constant.BuildStatus;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.service.jobbuild.impl.JobBuildServiceImpl;
import firefly.service.jobconfig.IJobRelationService;
import firefly.service.stagebuild.IStageBuildService;
import firefly.service.stageconfig.IStageConfigService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

/**
 * Stage 何时结束的判定规则。测试用的 Stage 有两条 Job Chain：A1 → A2，以及只有一个 Job 的 B1；
 * A2 和 B1 是尾 Job。
 */
@ExtendWith(MockitoExtension.class)
class JobBuildServiceImplTests {

    private static final long STAGE_CONFIG_ID = 20L;
    private static final long A1 = 61L;
    private static final long A2 = 62L;
    private static final long B1 = 63L;

    @Mock
    private IJobBuildDao jobBuildDao;

    @Mock
    private IStageBuildService stageBuildService;

    @Mock
    private IJobRelationService jobRelationService;

    @Mock
    private IStageConfigService stageConfigService;

    @InjectMocks
    private JobBuildServiceImpl jobBuildService;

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
