package firefly.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.Test;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 构建、Stage 和 Job 的时间，跟着真实的执行走：部署失败、重试、再成功；以及处理被中断的部署 Job，由人工
 * 重试它的消息接着运行。时间用 JdbcTemplate 直接从表里读。
 *
 * <p>测试在操作前后各取一次当前时间，库里的时间必须落在这两次之间。库里的时间截到了微秒，所以作为下限的
 * 那一次也截到微秒（{@link #now()}），否则同一微秒里写下的时间会比它早。
 */
class BuildTimesIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    /** 构建的三个时间。 */
    private record BuildTimes(Instant createdAt, Instant startedAt, Instant finishedAt) {

    }

    /** 一个 Stage 或 Job 的开始和结束时间。 */
    private record Times(Instant startedAt, Instant finishedAt) {

        static final Times NONE = new Times(null, null);
    }

    /**
     * 第一轮部署失败：跑过的有了时间，先后次序和消息的先后一致；失败的 Stage 里没有开始的 Job 和后面的 Stage
     * 没有时间。重试之后，构建从认领开始重新计时，重置的 Stage 和 Job 清掉时间，已经成功的不变；第二轮成功
     * 之后，重置过的都有了新的时间。
     */
    @Test
    void theTimesFollowTheCurrentAttemptThroughAFailureAndARetry() throws Exception {
        Instant beforeTrigger = now();
        Long buildId =
            startDeployBuild(
                stage(textJob("build")),
                stage(deployJob("order-service") + "," + textJob("verify")),
                stage(textJob("notify")));
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Failed", 3, "boom\n")));
        processMessagesSuccessfully();
        Instant afterFailure = Instant.now();

        assertEquals("FAILURE/0", pipelineState(buildId));
        assertEquals(
            Map.of(
                "demo-stage-0", "SUCCESS/0",
                "demo-stage-1", "FAILURE/0",
                "demo-stage-2", "PENDING/0"),
            stageStates(buildId));
        assertEquals(
            Map.of(
                "build", "SUCCESS/0",
                "order-service", "FAILURE/0",
                "verify", "PENDING/0",
                "notify", "PENDING/0"),
            jobStates(buildId));
        BuildTimes failed = buildTimes(buildId);
        Map<String, Times> failedStages = stageTimes(buildId);
        Map<String, Times> failedJobs = jobTimes(buildId);
        assertInOrder(
            beforeTrigger,
            failed.createdAt(),
            failed.startedAt(),
            failedStages.get("demo-stage-0").startedAt(),
            failedJobs.get("build").startedAt(),
            failedJobs.get("build").finishedAt(),
            failedStages.get("demo-stage-0").finishedAt(),
            failedStages.get("demo-stage-1").startedAt(),
            failedJobs.get("order-service").startedAt(),
            failedJobs.get("order-service").finishedAt(),
            failedStages.get("demo-stage-1").finishedAt(),
            failed.finishedAt(),
            afterFailure);
        assertEquals(Times.NONE, failedJobs.get("verify"));
        assertEquals(Times.NONE, failedStages.get("demo-stage-2"));
        assertEquals(Times.NONE, failedJobs.get("notify"));

        Instant beforeRetry = now();
        retryBuild(buildId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.executionAttempt").value(1));
        Instant afterRetry = Instant.now();

        BuildTimes retried = buildTimes(buildId);
        assertEquals(failed.createdAt(), retried.createdAt());
        assertInOrder(beforeRetry, retried.startedAt(), afterRetry);
        assertNull(retried.finishedAt());
        Map<String, Times> retriedStages = stageTimes(buildId);
        Map<String, Times> retriedJobs = jobTimes(buildId);
        assertEquals(failedStages.get("demo-stage-0"), retriedStages.get("demo-stage-0"));
        assertEquals(failedJobs.get("build"), retriedJobs.get("build"));
        assertEquals(Times.NONE, retriedStages.get("demo-stage-1"));
        assertEquals(Times.NONE, retriedStages.get("demo-stage-2"));
        for (String job : List.of("order-service", "verify", "notify")) {
            assertEquals(Times.NONE, retriedJobs.get(job), job);
        }

        artifactService.reset();
        expectDownload();
        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "ok\n")));
        processMessagesSuccessfully();
        Instant afterSuccess = Instant.now();

        assertEquals("SUCCESS/1", pipelineState(buildId));
        BuildTimes succeeded = buildTimes(buildId);
        Map<String, Times> stages = stageTimes(buildId);
        Map<String, Times> jobs = jobTimes(buildId);
        // 重试不再发送 Pipeline RUNNING 消息，构建的开始时间还是认领的那一刻。
        assertEquals(failed.createdAt(), succeeded.createdAt());
        assertEquals(retried.startedAt(), succeeded.startedAt());
        assertInOrder(
            succeeded.startedAt(),
            stages.get("demo-stage-1").startedAt(),
            jobs.get("order-service").startedAt(),
            jobs.get("order-service").finishedAt(),
            jobs.get("verify").startedAt(),
            jobs.get("verify").finishedAt(),
            stages.get("demo-stage-1").finishedAt(),
            stages.get("demo-stage-2").startedAt(),
            jobs.get("notify").startedAt(),
            jobs.get("notify").finishedAt(),
            stages.get("demo-stage-2").finishedAt(),
            succeeded.finishedAt(),
            afterSuccess);
        // 第一轮就成功了的 Stage 和 Job 没有再运行，时间还是第一轮的。
        assertEquals(failedStages.get("demo-stage-0"), stages.get("demo-stage-0"));
        assertEquals(failedJobs.get("build"), jobs.get("build"));
    }

    /**
     * Runner 抛出了异常而命令已经发出：Job 停在 RUNNING，它的消息失败。人工重试这条消息之后接着运行，Job 的
     * 开始时间还是第一次的，结束时间这时才写下，构建在它之后结束。
     */
    @Test
    void anInterruptedJobKeepsItsStartTimeWhenItsMessageIsRetried() throws Exception {
        Instant beforeTrigger = now();
        Long buildId = startDeployBuild(stage(deployJob("order-service")));
        expectDownload();
        ecs.onResult(
            invocationId -> {
                throw new IllegalArgumentException("a bug in the result handling");
            });

        List<String> failed = processMessages();

        assertEquals(1, failed.size());
        assertEquals(Map.of("order-service", "RUNNING/0"), jobStates(buildId));
        Times interrupted = jobTimes(buildId).get("order-service");
        assertInOrder(
            beforeTrigger,
            stageTimes(buildId).get("demo-stage-0").startedAt(),
            interrupted.startedAt(),
            Instant.now());
        assertNull(interrupted.finishedAt());

        ecs.onResult(
            invocationId -> Optional.of(FakeVolcanoEcsClient.finished("Success", 0, "")));
        Instant beforeResume = now();
        retryJobMessage(failed.getFirst())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.processingStatus").value("SUCCESS"));
        processMessagesSuccessfully();
        Instant afterResume = Instant.now();

        assertEquals("SUCCESS/0", pipelineState(buildId));
        Times resumed = jobTimes(buildId).get("order-service");
        assertEquals(interrupted.startedAt(), resumed.startedAt());
        assertInOrder(
            beforeResume,
            resumed.finishedAt(),
            stageTimes(buildId).get("demo-stage-0").finishedAt(),
            buildTimes(buildId).finishedAt(),
            afterResume);
    }

    /** 作为下限的当前时间：截到微秒，和库里的时间一样。 */
    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** 每个时间都有值，并且没有一个早于它前面的那个。 */
    private static void assertInOrder(Instant... times) {
        for (int i = 0; i < times.length; i++) {
            assertNotNull(times[i], "time " + i + " of " + Arrays.toString(times));
            if (i > 0) {
                assertFalse(
                    times[i].isBefore(times[i - 1]),
                    "time " + i + " is before time " + (i - 1) + ": " + Arrays.toString(times));
            }
        }
    }

    private BuildTimes buildTimes(Long pipelineBuildId) {
        return jdbcTemplate.queryForObject(
            "SELECT created_at, started_at, finished_at FROM pipeline_build WHERE id = ?",
            (row, number) ->
                new BuildTimes(
                    instant(row, "created_at"),
                    instant(row, "started_at"),
                    instant(row, "finished_at")),
            pipelineBuildId);
    }

    /** 各个 Stage 的时间，按名称。 */
    private Map<String, Times> stageTimes(Long pipelineBuildId) {
        return times(
            """
            SELECT c.stage_name, b.started_at, b.finished_at
              FROM stage_build b JOIN stage_config c ON c.id = b.stage_id
             WHERE b.pipeline_build_id = ?
            """,
            pipelineBuildId);
    }

    /** 各个 Job 的时间，按名称。 */
    private Map<String, Times> jobTimes(Long pipelineBuildId) {
        return times(
            """
            SELECT c.job_name, b.started_at, b.finished_at
              FROM job_build b
              JOIN job_config c ON c.id = b.job_id
              JOIN stage_build s ON s.id = b.stage_build_id
             WHERE s.pipeline_build_id = ?
            """,
            pipelineBuildId);
    }

    private Map<String, Times> times(String sql, Long pipelineBuildId) {
        Map<String, Times> times = new TreeMap<>();
        jdbcTemplate.query(
            sql,
            row -> {
                times.put(
                    row.getString(1),
                    new Times(instant(row, "started_at"), instant(row, "finished_at")));
            },
            pipelineBuildId);
        return times;
    }

    /** 库里的时间是 UTC。 */
    private static Instant instant(ResultSet row, String column) throws SQLException {
        LocalDateTime utc = row.getObject(column, LocalDateTime.class);
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
}
