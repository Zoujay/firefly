package firefly.service.pipelinebuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import firefly.bean.dto.PipelineBuildDto;
import firefly.constant.BuildStatus;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.model.pipeline.PipelineBuild;
import firefly.service.pipelinebuild.impl.PipelineBuildServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 构建的时间：建单时记下触发时间，Pipeline 消息写下开始和结束时间。时间都取自注入的时钟，写成 UTC 并截到
 * 微秒。
 */
@ExtendWith(MockitoExtension.class)
class PipelineBuildStatusTimeTests {

    private static final long PIPELINE_BUILD_ID = 42L;

    /** 时钟的当前时间不在整微秒上，也不在 UTC 的零点附近，截断和时区都能看出来。 */
    private static final Instant NOW = Instant.parse("2026-12-23T03:20:00.123456789Z");

    /** NOW 写进数据库时的样子：UTC，截到微秒。 */
    private static final LocalDateTime NOW_UTC = LocalDateTime.parse("2026-12-23T03:20:00.123456");

    @Mock
    private IPipelineBuildDao pipelineBuildDao;

    @Mock
    private Clock clock;

    @InjectMocks
    private PipelineBuildServiceImpl pipelineBuildService;

    @BeforeEach
    void fixTheClock() {
        lenient().when(clock.instant()).thenReturn(NOW);
    }

    /** 新建的构建记下触发时间；它还没有开始，也没有结束。 */
    @Test
    void recordsTheTriggerTimeOfANewBuild() {
        pipelineBuildService.savePipelineBuild(
            new PipelineBuildDto()
                .setPipelineID(7L)
                .setBuildStatus(BuildStatus.PENDING)
                .setExecutionAttempt(0));

        ArgumentCaptor<PipelineBuild> saved = ArgumentCaptor.forClass(PipelineBuild.class);
        verify(pipelineBuildDao).save(saved.capture());
        PipelineBuild build = saved.getValue();
        assertEquals(7L, build.getPipelineID());
        assertEquals(BuildStatus.PENDING, build.getPipelineStatus());
        assertEquals(0, build.getExecutionAttempt());
        assertEquals(NOW_UTC, build.getCreatedAt());
        assertNull(build.getStartedAt());
        assertNull(build.getFinishedAt());
    }

    /** Pipeline RUNNING 消息：改成 RUNNING，带着时钟的当前时间作为开始时间。 */
    @Test
    void marksTheBuildRunningWithTheCurrentTime() {
        when(pipelineBuildDao.markPipelineBuildRunning(PIPELINE_BUILD_ID, 0, NOW_UTC))
            .thenReturn(1);

        assertTrue(
            pipelineBuildService.updatePipelineBuildStatus(
                PIPELINE_BUILD_ID, BuildStatus.RUNNING, 0));

        verify(pipelineBuildDao).markPipelineBuildRunning(PIPELINE_BUILD_ID, 0, NOW_UTC);
        verifyNoMoreInteractions(pipelineBuildDao);
    }

    /** Pipeline 终态消息：改成终态，带着时钟的当前时间作为结束时间。 */
    @ParameterizedTest
    @EnumSource(
        value = BuildStatus.class,
        names = {"SUCCESS", "FAILURE"})
    void marksTheBuildFinishedWithTheCurrentTime(BuildStatus status) {
        when(pipelineBuildDao.markPipelineBuildFinished(PIPELINE_BUILD_ID, status, 1, NOW_UTC))
            .thenReturn(1);

        assertTrue(pipelineBuildService.updatePipelineBuildStatus(PIPELINE_BUILD_ID, status, 1));

        verify(pipelineBuildDao).markPipelineBuildFinished(PIPELINE_BUILD_ID, status, 1, NOW_UTC);
        verifyNoMoreInteractions(pipelineBuildDao);
    }

    /** 构建不存在，或者消息的尝试已经过期：什么都没有改。 */
    @Test
    void returnsFalseWhenNoBuildMatchesTheAttempt() {
        when(pipelineBuildDao.markPipelineBuildFinished(
            PIPELINE_BUILD_ID, BuildStatus.SUCCESS, 0, NOW_UTC))
            .thenReturn(0);

        assertFalse(
            pipelineBuildService.updatePipelineBuildStatus(
                PIPELINE_BUILD_ID, BuildStatus.SUCCESS, 0));
    }

    /** 不会有 Pipeline PENDING 消息：构建只在建单时是 PENDING。 */
    @Test
    void rejectsSettingTheBuildBackToPending() {
        IllegalArgumentException exception =
            assertThrows(
                IllegalArgumentException.class,
                () ->
                    pipelineBuildService.updatePipelineBuildStatus(
                        PIPELINE_BUILD_ID, BuildStatus.PENDING, 0));

        assertEquals(
            "Pipeline build status cannot be set to PENDING: 42", exception.getMessage());
        verifyNoInteractions(pipelineBuildDao);
    }
}
