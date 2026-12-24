package firefly.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;

import firefly.constant.BuildStatus;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.model.job.JobBuild;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.stage.StageBuild;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;

/**
 * 构建、Stage 和 Job 的时间写入，在真实的 MySQL 上：哪些写入带着条件，哪些只在还没有值时才写，以及每个
 * 写入只改给定 ID 和尝试的那一行。
 *
 * <p>每个写入之后重新查出整行，和写入之前的那一行比较：只有预期的列变了。行用 saveAndFlush 插入，外部 ID
 * 是随机的，测试结束时删掉。声明在接口上的 @Modifying 查询不会从 Spring Data 那里得到事务，所以每次调用都
 * 包在 TransactionTemplate 里。
 */
@FireflyIntegrationTest
class BuildTimeWritesIntegrationTests {

    /** 触发时间，所有写入都不改它。 */
    private static final LocalDateTime CREATED = LocalDateTime.parse("2026-12-23T00:59:59.999999");

    // 依次往后的几个时间，都带着微秒，能看出有没有丢精度。
    private static final LocalDateTime T1 = LocalDateTime.parse("2026-12-23T01:00:00.000001");
    private static final LocalDateTime T2 = LocalDateTime.parse("2026-12-23T01:00:05.250002");
    private static final LocalDateTime T3 = LocalDateTime.parse("2026-12-23T01:00:09.999999");

    @Autowired
    private IPipelineBuildDao pipelineBuildDao;

    @Autowired
    private IStageBuildDao stageBuildDao;

    @Autowired
    private IJobBuildDao jobBuildDao;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private final List<Long> pipelineBuildIds = new ArrayList<>();
    private final List<Long> stageBuildIds = new ArrayList<>();
    private final List<Long> jobBuildIds = new ArrayList<>();

    @AfterEach
    void deleteTheRows() {
        jobBuildDao.deleteAllById(jobBuildIds);
        stageBuildDao.deleteAllById(stageBuildIds);
        pipelineBuildDao.deleteAllById(pipelineBuildIds);
    }

    // ---- 构建 ----

    /** 开始运行：开始时间只写一次。同一条消息再处理一次时仍然更新到行，时间不变。 */
    @Test
    void markingABuildRunningWritesTheStartTimeOnlyOnce() {
        PipelineBuild build = insertPipelineBuild(BuildStatus.PENDING, 0, null, null);

        assertEquals(
            1, write(() -> pipelineBuildDao.markPipelineBuildRunning(build.getId(), 0, T1)));
        PipelineBuild running = reload(build);
        assertEquals(
            copyOf(build).setPipelineStatus(BuildStatus.RUNNING).setStartedAt(T1), running);

        assertEquals(
            1, write(() -> pipelineBuildDao.markPipelineBuildRunning(build.getId(), 0, T2)));
        assertEquals(running, reload(build));
    }

    /** 重试认领时已经写下的开始时间，也不会被开始运行覆盖。 */
    @Test
    void markingABuildRunningKeepsTheStartTimeOfTheRetryClaim() {
        PipelineBuild build = insertPipelineBuild(BuildStatus.RUNNING, 1, T1, null);

        assertEquals(
            1, write(() -> pipelineBuildDao.markPipelineBuildRunning(build.getId(), 1, T2)));
        assertEquals(copyOf(build), reload(build));
    }

    /** 结束：结束时间只写一次，开始时间不动。同一条消息再处理一次时时间不变。 */
    @Test
    void markingABuildFinishedWritesTheEndTimeOnlyOnce() {
        PipelineBuild build = insertPipelineBuild(BuildStatus.RUNNING, 0, T1, null);

        assertEquals(
            1,
            write(
                () ->
                    pipelineBuildDao.markPipelineBuildFinished(
                        build.getId(), BuildStatus.SUCCESS, 0, T2)));
        PipelineBuild finished = reload(build);
        assertEquals(
            copyOf(build).setPipelineStatus(BuildStatus.SUCCESS).setFinishedAt(T2), finished);

        assertEquals(
            1,
            write(
                () ->
                    pipelineBuildDao.markPipelineBuildFinished(
                        build.getId(), BuildStatus.SUCCESS, 0, T3)));
        assertEquals(finished, reload(build));
    }

    /** 认领重试：下一次尝试，从 now 开始计时，上一轮的结束时间清掉；触发时间不变。 */
    @Test
    void claimingARetryStartsTheNextAttemptNowAndClearsTheEndTime() {
        PipelineBuild build = insertPipelineBuild(BuildStatus.FAILURE, 0, T1, T2);

        assertEquals(1, write(() -> claimRetry(build, T3)));
        PipelineBuild claimed = reload(build);
        assertEquals(
            copyOf(build)
                .setPipelineStatus(BuildStatus.RUNNING)
                .setExecutionAttempt(1)
                .setStartedAt(T3)
                .setFinishedAt(null),
            claimed);

        // 已经不是 FAILURE：认领不到，什么都不改。
        assertEquals(0, write(() -> claimRetry(build, T3.plusSeconds(1))));
        assertEquals(claimed, reload(build));
    }

    /** 每个写入只改给定 ID 和尝试的那一行：尝试不对时更新不到行，另一次构建始终不变。 */
    @Test
    void buildWritesChangeOnlyTheGivenBuildAndAttempt() {
        PipelineBuild build = insertPipelineBuild(BuildStatus.PENDING, 1, null, null);
        PipelineBuild other = insertPipelineBuild(BuildStatus.PENDING, 1, null, null);

        assertEquals(
            0, write(() -> pipelineBuildDao.markPipelineBuildRunning(build.getId(), 0, T1)));
        assertEquals(
            0,
            write(
                () ->
                    pipelineBuildDao.markPipelineBuildFinished(
                        build.getId(), BuildStatus.FAILURE, 0, T1)));
        assertEquals(copyOf(build), reload(build));

        assertEquals(
            1, write(() -> pipelineBuildDao.markPipelineBuildRunning(build.getId(), 1, T1)));
        assertEquals(
            1,
            write(
                () ->
                    pipelineBuildDao.markPipelineBuildFinished(
                        build.getId(), BuildStatus.FAILURE, 1, T2)));
        assertEquals(1, write(() -> claimRetry(build, T3)));
        assertEquals(
            copyOf(build)
                .setPipelineStatus(BuildStatus.RUNNING)
                .setExecutionAttempt(2)
                .setStartedAt(T3),
            reload(build));
        assertEquals(copyOf(other), reload(other));
    }

    // ---- Stage ----

    /** 开始运行：开始时间只写一次，同一条消息再处理一次时时间不变。 */
    @Test
    void markingAStageRunningWritesTheStartTimeOnlyOnce() {
        StageBuild stage = insertStageBuild(BuildStatus.PENDING, 0, null, null);

        assertEquals(1, write(() -> stageBuildDao.markStageBuildRunning(stage.getId(), 0, T1)));
        StageBuild running = reload(stage);
        assertEquals(copyOf(stage).setStageStatus(BuildStatus.RUNNING).setStartedAt(T1), running);

        assertEquals(1, write(() -> stageBuildDao.markStageBuildRunning(stage.getId(), 0, T2)));
        assertEquals(running, reload(stage));
    }

    /**
     * 结束时间由 Stage 真正结束的那次条件转换写下；之后的 Stage 终态消息再写一次终态，仍然更新到行，但保留
     * 这个时间。
     */
    @Test
    void theTerminalStageMessageKeepsTheEndTimeOfTheTransition() {
        StageBuild stage = insertStageBuild(BuildStatus.RUNNING, 0, T1, null);

        assertEquals(
            1, write(() -> transition(stage, BuildStatus.RUNNING, BuildStatus.SUCCESS, 0, T2)));
        StageBuild finished = reload(stage);
        assertEquals(copyOf(stage).setStageStatus(BuildStatus.SUCCESS).setFinishedAt(T2), finished);

        assertEquals(
            1,
            write(
                () ->
                    stageBuildDao.markStageBuildFinished(
                        BuildStatus.SUCCESS, stage.getId(), 0, T3)));
        assertEquals(finished, reload(stage));
    }

    /** 没有经过转换的 Stage（结束时间还是 NULL），终态消息写下自己的时间。 */
    @Test
    void theTerminalStageMessageWritesTheEndTimeWhenNoneIsSet() {
        StageBuild stage = insertStageBuild(BuildStatus.RUNNING, 0, T1, null);

        assertEquals(
            1,
            write(
                () ->
                    stageBuildDao.markStageBuildFinished(
                        BuildStatus.FAILURE, stage.getId(), 0, T2)));
        assertEquals(
            copyOf(stage).setStageStatus(BuildStatus.FAILURE).setFinishedAt(T2), reload(stage));
    }

    /** 转换带着条件：Stage 已经不是 expectedStatus 时更新不到行，状态和结束时间都不变。 */
    @Test
    void aTransitionFromAnotherStatusChangesNothing() {
        StageBuild stage = insertStageBuild(BuildStatus.SUCCESS, 0, T1, T2);

        assertEquals(
            0, write(() -> transition(stage, BuildStatus.RUNNING, BuildStatus.FAILURE, 0, T3)));
        assertEquals(copyOf(stage), reload(stage));
    }

    /** 每个写入只改给定 ID 和尝试的那一行：尝试不对时更新不到行，另一个 Stage 始终不变。 */
    @Test
    void stageWritesChangeOnlyTheGivenStageAndAttempt() {
        StageBuild stage = insertStageBuild(BuildStatus.PENDING, 1, null, null);
        StageBuild other = insertStageBuild(BuildStatus.PENDING, 1, null, null);

        assertEquals(0, write(() -> stageBuildDao.markStageBuildRunning(stage.getId(), 0, T1)));
        assertEquals(
            0,
            write(
                () ->
                    stageBuildDao.markStageBuildFinished(
                        BuildStatus.FAILURE, stage.getId(), 0, T1)));
        assertEquals(copyOf(stage), reload(stage));

        assertEquals(1, write(() -> stageBuildDao.markStageBuildRunning(stage.getId(), 1, T1)));
        assertEquals(
            0, write(() -> transition(stage, BuildStatus.RUNNING, BuildStatus.FAILURE, 0, T2)));
        assertEquals(
            1, write(() -> transition(stage, BuildStatus.RUNNING, BuildStatus.FAILURE, 1, T2)));
        assertEquals(
            1,
            write(
                () ->
                    stageBuildDao.markStageBuildFinished(
                        BuildStatus.FAILURE, stage.getId(), 1, T3)));
        assertEquals(
            copyOf(stage).setStageStatus(BuildStatus.FAILURE).setStartedAt(T1).setFinishedAt(T2),
            reload(stage));
        assertEquals(copyOf(other), reload(other));
    }

    // ---- Job ----

    /** 开始运行：PENDING → RUNNING，写下开始时间。 */
    @Test
    void startingAPendingJobWritesTheStartTime() {
        JobBuild job = insertJobBuild(BuildStatus.PENDING, 0, null, null);

        assertEquals(1, write(() -> jobBuildDao.startJobBuild(job.getId(), 0, T1)));
        assertEquals(copyOf(job).setJobStatus(BuildStatus.RUNNING).setStartedAt(T1), reload(job));
    }

    /** 处理被中断的 Job 已经是 RUNNING：再开始一次更新不到行，开始时间保留第一次的。 */
    @Test
    void startingARunningJobAgainKeepsTheFirstStartTime() {
        JobBuild job = insertJobBuild(BuildStatus.RUNNING, 0, T1, null);

        assertEquals(0, write(() -> jobBuildDao.startJobBuild(job.getId(), 0, T2)));
        assertEquals(copyOf(job), reload(job));
    }

    /** 结束：RUNNING → 终态，写下结束时间，开始时间不动。 */
    @Test
    void finishingARunningJobWritesTheEndTime() {
        JobBuild job = insertJobBuild(BuildStatus.RUNNING, 0, T1, null);

        assertEquals(
            1, write(() -> jobBuildDao.finishJobBuild(job.getId(), BuildStatus.FAILURE, 0, T2)));
        assertEquals(copyOf(job).setJobStatus(BuildStatus.FAILURE).setFinishedAt(T2), reload(job));
    }

    /** 不在运行的 Job 结束不了：还没开始的，和已经结束的，都更新不到行。 */
    @Test
    void finishingAJobThatIsNotRunningChangesNothing() {
        JobBuild pending = insertJobBuild(BuildStatus.PENDING, 0, null, null);
        JobBuild finished = insertJobBuild(BuildStatus.SUCCESS, 0, T1, T2);

        assertEquals(
            0,
            write(() -> jobBuildDao.finishJobBuild(pending.getId(), BuildStatus.SUCCESS, 0, T3)));
        assertEquals(
            0,
            write(() -> jobBuildDao.finishJobBuild(finished.getId(), BuildStatus.FAILURE, 0, T3)));
        assertEquals(copyOf(pending), reload(pending));
        assertEquals(copyOf(finished), reload(finished));
    }

    /** 每个写入只改给定 ID 和尝试的那一行：尝试不对时更新不到行，另一个 Job 始终不变。 */
    @Test
    void jobWritesChangeOnlyTheGivenJobAndAttempt() {
        JobBuild job = insertJobBuild(BuildStatus.PENDING, 1, null, null);
        JobBuild other = insertJobBuild(BuildStatus.PENDING, 1, null, null);

        assertEquals(0, write(() -> jobBuildDao.startJobBuild(job.getId(), 0, T1)));
        assertEquals(copyOf(job), reload(job));

        assertEquals(1, write(() -> jobBuildDao.startJobBuild(job.getId(), 1, T1)));
        assertEquals(
            0, write(() -> jobBuildDao.finishJobBuild(job.getId(), BuildStatus.SUCCESS, 0, T2)));
        assertEquals(
            1, write(() -> jobBuildDao.finishJobBuild(job.getId(), BuildStatus.SUCCESS, 1, T2)));
        assertEquals(
            copyOf(job).setJobStatus(BuildStatus.SUCCESS).setStartedAt(T1).setFinishedAt(T2),
            reload(job));
        assertEquals(copyOf(other), reload(other));
    }

    // ---- 工具 ----

    /** 在一个事务里执行一个写入，返回更新到的行数。 */
    private int write(IntSupplier update) {
        Integer rows = transactionTemplate.execute(status -> update.getAsInt());
        return rows == null ? -1 : rows;
    }

    private int claimRetry(PipelineBuild build, LocalDateTime now) {
        return pipelineBuildDao.claimRetry(
            build.getId(), BuildStatus.FAILURE, BuildStatus.RUNNING, now);
    }

    private int transition(
        StageBuild stage,
        BuildStatus expectedStatus,
        BuildStatus targetStatus,
        int executionAttempt,
        LocalDateTime now) {
        return stageBuildDao.transitionStageBuildStatus(
            stage.getId(), expectedStatus, targetStatus, executionAttempt, now);
    }

    private PipelineBuild insertPipelineBuild(
        BuildStatus status,
        int executionAttempt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
        PipelineBuild build =
            pipelineBuildDao.saveAndFlush(
                new PipelineBuild()
                    .setPipelineID(randomId())
                    .setPipelineStatus(status)
                    .setExecutionAttempt(executionAttempt)
                    .setCreatedAt(CREATED)
                    .setStartedAt(startedAt)
                    .setFinishedAt(finishedAt));
        pipelineBuildIds.add(build.getId());
        return build;
    }

    private StageBuild insertStageBuild(
        BuildStatus status,
        int executionAttempt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
        StageBuild stage =
            stageBuildDao.saveAndFlush(
                new StageBuild()
                    .setPipelineBuildID(randomId())
                    .setStageID(randomId())
                    .setStageStatus(status)
                    .setExecutionAttempt(executionAttempt)
                    .setStartedAt(startedAt)
                    .setFinishedAt(finishedAt));
        stageBuildIds.add(stage.getId());
        return stage;
    }

    private JobBuild insertJobBuild(
        BuildStatus status,
        int executionAttempt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
        JobBuild job =
            jobBuildDao.saveAndFlush(
                new JobBuild()
                    .setStageBuildID(randomId())
                    .setJobID(randomId())
                    .setJobStatus(status)
                    .setExecutionAttempt(executionAttempt)
                    .setStartedAt(startedAt)
                    .setFinishedAt(finishedAt));
        jobBuildIds.add(job.getId());
        return job;
    }

    /** 数据库里现在的那一行，每次都是新查出来的对象。 */
    private PipelineBuild reload(PipelineBuild build) {
        return pipelineBuildDao.findById(build.getId()).orElseThrow();
    }

    private StageBuild reload(StageBuild stage) {
        return stageBuildDao.findById(stage.getId()).orElseThrow();
    }

    private JobBuild reload(JobBuild job) {
        return jobBuildDao.findById(job.getId()).orElseThrow();
    }

    /** 插入时的那一行的副本，用来写出期望的样子。 */
    private static PipelineBuild copyOf(PipelineBuild build) {
        return new PipelineBuild()
            .setId(build.getId())
            .setPipelineID(build.getPipelineID())
            .setPipelineStatus(build.getPipelineStatus())
            .setExecutionAttempt(build.getExecutionAttempt())
            .setCreatedAt(build.getCreatedAt())
            .setStartedAt(build.getStartedAt())
            .setFinishedAt(build.getFinishedAt());
    }

    private static StageBuild copyOf(StageBuild stage) {
        return new StageBuild()
            .setId(stage.getId())
            .setPipelineBuildID(stage.getPipelineBuildID())
            .setStageID(stage.getStageID())
            .setStageStatus(stage.getStageStatus())
            .setExecutionAttempt(stage.getExecutionAttempt())
            .setStartedAt(stage.getStartedAt())
            .setFinishedAt(stage.getFinishedAt());
    }

    private static JobBuild copyOf(JobBuild job) {
        return new JobBuild()
            .setId(job.getId())
            .setJobID(job.getJobID())
            .setStageBuildID(job.getStageBuildID())
            .setJobStatus(job.getJobStatus())
            .setExecutionAttempt(job.getExecutionAttempt())
            .setStartedAt(job.getStartedAt())
            .setFinishedAt(job.getFinishedAt());
    }

    private static long randomId() {
        return ThreadLocalRandom.current().nextLong(1_000_000L, Long.MAX_VALUE);
    }
}
