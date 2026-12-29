package firefly.service.stagebuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import firefly.bean.dto.StageBuildDto;
import firefly.constant.BuildStatus;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.model.stage.StageBuild;
import firefly.service.stagebuild.impl.StageBuildServiceImpl;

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
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class StageBuildServiceImplTests {

    private static final Instant NOW = Instant.parse("2026-12-23T03:20:00.123456789Z");

    /** NOW 写进数据库时的样子：UTC，截到微秒。 */
    private static final LocalDateTime NOW_UTC = LocalDateTime.parse("2026-12-23T03:20:00.123456");

    @Mock
    private IStageBuildDao stageBuildDao;

    @Mock
    private Clock clock;

    @InjectMocks
    private StageBuildServiceImpl stageBuildService;

    @BeforeEach
    void fixTheClock() {
        lenient().when(clock.instant()).thenReturn(NOW);
    }

    @Test
    void includesBuildIdWhenMappingEntityToDto() {
        StageBuild stageBuild =
            new StageBuild()
                .setId(10L)
                .setStageID(20L)
                .setPipelineBuildID(30L)
                .setStageStatus(BuildStatus.RUNNING);
        when(stageBuildDao.findById(10L)).thenReturn(Optional.of(stageBuild));

        StageBuildDto result = stageBuildService.getStageBuildByID(10L);

        assertEquals(10L, result.getStageBuildID());
        assertEquals(20L, result.getStageConfigID());
        assertEquals(30L, result.getPipelineBuildID());
        assertEquals(BuildStatus.RUNNING, result.getStatus());
    }

    @Test
    void scopesStageBuildLookupToPipelineBuild() {
        StageBuild stageBuild =
            new StageBuild()
                .setId(10L)
                .setStageID(20L)
                .setPipelineBuildID(30L)
                .setStageStatus(BuildStatus.PENDING);
        when(stageBuildDao.getStageBuildByStageConfigIDAndPipelineBuildID(20L, 30L))
            .thenReturn(Optional.of(stageBuild));

        StageBuildDto result =
            stageBuildService.getStageBuildByStageConfigIDAndPipelineBuildID(20L, 30L);

        verify(stageBuildDao).getStageBuildByStageConfigIDAndPipelineBuildID(20L, 30L);
        assertEquals(10L, result.getStageBuildID());
        assertEquals(20L, result.getStageConfigID());
        assertEquals(30L, result.getPipelineBuildID());
    }

    @Test
    void returnsTrueWhenAtomicStatusTransitionUpdatesTheStage() {
        when(stageBuildDao.transitionStageBuildStatus(
            10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0, NOW_UTC))
            .thenReturn(1);

        Boolean transitioned =
            stageBuildService.transitionStageBuildStatus(
                10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0);

        assertTrue(transitioned);
        verify(stageBuildDao)
            .transitionStageBuildStatus(10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0, NOW_UTC);
    }

    @Test
    void returnsFalseWhenAnotherThreadAlreadyChangedTheStageStatus() {
        when(stageBuildDao.transitionStageBuildStatus(
            10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0, NOW_UTC))
            .thenReturn(0);

        Boolean transitioned =
            stageBuildService.transitionStageBuildStatus(
                10L, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0);

        assertFalse(transitioned);
    }

    /** Stage 只会结束成 SUCCESS 或 FAILURE；别的目标是调用方的错误，什么都不写。 */
    @ParameterizedTest
    @EnumSource(
        value = BuildStatus.class,
        names = {"PENDING", "RUNNING"})
    void rejectsATransitionToAStatusThatDoesNotEndTheStage(BuildStatus target) {
        IllegalArgumentException exception =
            assertThrows(
                IllegalArgumentException.class,
                () ->
                    stageBuildService.transitionStageBuildStatus(
                        10L, BuildStatus.RUNNING, target, 0));

        assertEquals(
            "Stage build transition target must be SUCCESS or FAILURE: " + target,
            exception.getMessage());
        verifyNoInteractions(stageBuildDao);
    }

    /** Stage RUNNING 消息：改成 RUNNING，带着时钟的当前时间作为开始时间。 */
    @Test
    void marksTheStageRunningWithTheCurrentTime() {
        when(stageBuildDao.markStageBuildRunning(10L, 0, NOW_UTC)).thenReturn(1);

        assertTrue(stageBuildService.updateStageBuildStatusByID(BuildStatus.RUNNING, 10L, 0));

        verify(stageBuildDao).markStageBuildRunning(10L, 0, NOW_UTC);
        verifyNoMoreInteractions(stageBuildDao);
    }

    /** Stage 终态消息：再写一次终态，结束时间由 DAO 保留已经写下的那一个。 */
    @ParameterizedTest
    @EnumSource(
        value = BuildStatus.class,
        names = {"SUCCESS", "FAILURE"})
    void writesTheTerminalStatusAgainWithTheCurrentTime(BuildStatus status) {
        when(stageBuildDao.markStageBuildFinished(status, 10L, 0, NOW_UTC)).thenReturn(1);

        assertTrue(stageBuildService.updateStageBuildStatusByID(status, 10L, 0));

        verify(stageBuildDao).markStageBuildFinished(status, 10L, 0, NOW_UTC);
        verifyNoMoreInteractions(stageBuildDao);
    }

    /** Stage 构建不存在，或者消息的尝试已经过期。 */
    @Test
    void returnsFalseWhenNoStageBuildMatchesTheAttempt() {
        when(stageBuildDao.markStageBuildRunning(10L, 0, NOW_UTC)).thenReturn(0);

        assertFalse(stageBuildService.updateStageBuildStatusByID(BuildStatus.RUNNING, 10L, 0));
    }

    /** 不会有 Stage PENDING 消息：Stage 只在建单和重试时是 PENDING。 */
    @Test
    void rejectsSettingTheStageBackToPending() {
        IllegalArgumentException exception =
            assertThrows(
                IllegalArgumentException.class,
                () ->
                    stageBuildService.updateStageBuildStatusByID(
                        BuildStatus.PENDING, 10L, 0));

        assertEquals("Stage build status cannot be set to PENDING: 10", exception.getMessage());
        verifyNoInteractions(stageBuildDao);
    }
}
