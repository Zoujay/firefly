package firefly.service.messagecenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.bean.dto.message.TriggerJobMessage;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.dao.jobconfig.IJobConfigDao;
import firefly.dao.jobconfig.IJobRelationDao;
import firefly.dao.outbox.IOutboxEventDao;
import firefly.dao.pluginbuild.ITextPluginBuildDao;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.dao.stageconfig.IStageConfigDao;
import firefly.model.job.JobBuild;
import firefly.model.job.JobModel;
import firefly.model.job.JobRelation;
import firefly.model.plugin.TextPluginBuild;
import firefly.model.stage.StageBuild;
import firefly.model.stage.StageModel;
import firefly.service.outbox.OutboxPublisher;
import firefly.service.pluginbuild.IPluginBuild;
import firefly.service.pluginbuild.PluginExecution;
import firefly.service.pluginparser.PluginServiceParser;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 通过真实的 MessageCenter 和数据库证明：一个 Job 失败后，Stage 要等同一个 Stage 里还在运行的
 * Job 都结束才会失败，这期间不会再启动新的 Job。因此 Stage（以及随后的 Pipeline）一旦是
 * FAILURE，它下面就没有 Job 还在执行，重试不会把正在运行的 Job 再启动一遍。
 *
 * <p>修复之前，第一个 Job 失败时 Stage 立刻变成 FAILURE，并行的 Job 仍在运行。
 */
@FireflyIntegrationTest
class StageFailureWaitsForRunningJobsIntegrationTests {

    @Autowired
    private MessageCenter messageCenter;

    @Autowired
    private IStageConfigDao stageConfigDao;

    @Autowired
    private IStageBuildDao stageBuildDao;

    @Autowired
    private IJobConfigDao jobConfigDao;

    @Autowired
    private IJobBuildDao jobBuildDao;

    @Autowired
    private IJobRelationDao jobRelationDao;

    @Autowired
    private ITextPluginBuildDao textPluginBuildDao;

    @Autowired
    private IOutboxEventDao outboxEventDao;

    @Autowired
    private List<IPluginBuild> pluginBuildServices;

    // Outbox 行提交后会尝试发布到 Kafka；这个测试没有 Kafka，也不关心这一步。
    @MockitoBean
    private OutboxPublisher outboxPublisher;

    private final Map<PluginType, IPluginBuild> previousPluginBuildServices = new HashMap<>();

    private final List<StageModel> stageConfigs = new ArrayList<>();
    private final List<StageBuild> stageBuilds = new ArrayList<>();
    private final List<JobModel> jobConfigs = new ArrayList<>();
    private final List<JobBuild> jobBuilds = new ArrayList<>();
    private final List<JobRelation> jobRelations = new ArrayList<>();
    private final List<TextPluginBuild> pluginBuilds = new ArrayList<>();

    /**
     * PluginServiceParser 的注册表是静态的，里面放的是最后一个启动的 Spring 上下文的 Bean，而每个
     * 测试上下文连接的是各自的数据库。这个测试类可能复用更早启动的上下文，所以先把注册表换成本
     * 上下文的实现，否则启动 Job 时会到别的数据库里找 Plugin 构建；测试结束后再换回去。
     */
    @BeforeEach
    void usePluginBuildServicesOfThisContext() {
        previousPluginBuildServices.putAll(PluginServiceParser.PLUGIN_BUILD_MAP);
        for (IPluginBuild pluginBuildService : pluginBuildServices) {
            PluginServiceParser.PLUGIN_BUILD_MAP.put(
                pluginBuildService.getPluginType(), pluginBuildService);
        }
    }

    @AfterEach
    void restorePluginBuildServices() {
        PluginServiceParser.PLUGIN_BUILD_MAP.clear();
        PluginServiceParser.PLUGIN_BUILD_MAP.putAll(previousPluginBuildServices);
    }

    @AfterEach
    void deleteFixtures() {
        for (StageBuild stageBuild : stageBuilds) {
            for (BuildStatus status : List.of(BuildStatus.SUCCESS, BuildStatus.FAILURE)) {
                outboxEventDao
                    .findByMessageUUID(BusinessMessageUUID.stage(stageBuild.getId(), 0, status))
                    .ifPresent(outboxEventDao::delete);
            }
        }
        for (JobBuild jobBuild : jobBuilds) {
            outboxEventDao
                .findByMessageUUID(
                    BusinessMessageUUID.job(jobBuild.getId(), 0, BuildStatus.RUNNING))
                .ifPresent(outboxEventDao::delete);
        }
        textPluginBuildDao.deleteAll(pluginBuilds);
        jobRelationDao.deleteAll(jobRelations);
        jobBuildDao.deleteAll(jobBuilds);
        jobConfigDao.deleteAll(jobConfigs);
        stageBuildDao.deleteAll(stageBuilds);
        stageConfigDao.deleteAll(stageConfigs);
    }

    @Test
    void failsTheStageOnlyAfterTheJobsStillRunningHaveFinished() {
        // Job Chain A：A1。Job Chain B：B1 → B2。A1 和 B1 正在并行运行。
        StageBuild stage = runningStage();
        long a1Config = randomID();
        long b1Config = randomID();
        long b2Config = randomID();
        chain(stage, a1Config);
        chain(stage, b1Config, b2Config);
        JobBuild a1 = jobBuild(stage, a1Config, BuildStatus.RUNNING);
        JobBuild b1 = jobBuild(stage, b1Config, BuildStatus.RUNNING);
        JobBuild b2 = jobBuild(stage, b2Config, BuildStatus.PENDING);

        messageCenter.onJobMessage(result(a1, BuildStatus.FAILURE));

        // A1 失败了，但 B1 还在运行：Stage 保持 RUNNING，没有发出 Stage 失败的消息。
        assertEquals(BuildStatus.FAILURE, statusOf(a1));
        assertEquals(BuildStatus.RUNNING, statusOf(stage));
        assertFalse(stageMessageExists(stage, BuildStatus.FAILURE));

        messageCenter.onJobMessage(result(b1, BuildStatus.SUCCESS));

        // B1 结束后没有 Job 在运行了：Stage 失败，B2 不再启动，停在 PENDING 等待重试。
        assertEquals(BuildStatus.SUCCESS, statusOf(b1));
        assertEquals(BuildStatus.PENDING, statusOf(b2));
        assertFalse(jobStartMessageExists(b2));
        assertEquals(BuildStatus.FAILURE, statusOf(stage));
        assertTrue(stageMessageExists(stage, BuildStatus.FAILURE));
        assertFalse(stageMessageExists(stage, BuildStatus.SUCCESS));
    }

    @Test
    void doesNotStartAJobOnceAnotherJobOfTheStageHasFailed() {
        // A1 已经失败，C1 还在运行，所以 Stage 仍是 RUNNING；B1 的启动消息这时才被处理。
        StageBuild stage = runningStage();
        long a1Config = randomID();
        long b1Config = randomID();
        long c1Config = randomID();
        chain(stage, a1Config);
        chain(stage, b1Config);
        chain(stage, c1Config);
        jobBuild(stage, a1Config, BuildStatus.FAILURE);
        JobBuild b1 = jobBuild(stage, b1Config, BuildStatus.PENDING);
        JobBuild c1 = jobBuild(stage, c1Config, BuildStatus.RUNNING);

        Optional<PluginExecution> started = messageCenter.startJob(start(b1));

        assertEquals(Optional.empty(), started);
        assertEquals(BuildStatus.PENDING, statusOf(b1));

        messageCenter.onJobMessage(result(c1, BuildStatus.SUCCESS));

        assertEquals(BuildStatus.FAILURE, statusOf(stage));
        assertEquals(BuildStatus.PENDING, statusOf(b1));
    }

    @Test
    void neverLeavesAJobRunningUnderAFailedStage() throws Exception {
        // A1 上报失败的同时，B1 的启动消息也在处理。两者谁先拿到 Stage 行锁都可以，但结果只能是
        // 下面两种之一；不允许出现 Stage 已经失败、B1 却开始运行的情况。
        int startedFirst = 0;
        int failedFirst = 0;
        for (int round = 0; round < 12; round++) {
            StageBuild stage = runningStage();
            long a1Config = randomID();
            JobModel b1Config = textJobConfig();
            chain(stage, a1Config);
            chain(stage, b1Config.getId());
            JobBuild a1 = jobBuild(stage, a1Config, BuildStatus.RUNNING);
            JobBuild b1 = jobBuild(stage, b1Config.getId(), BuildStatus.PENDING);
            pluginBuild(b1);

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<Boolean> failure =
                    executor.submit(
                        () -> {
                            ready.countDown();
                            go.await(10, TimeUnit.SECONDS);
                            return messageCenter.onJobMessage(result(a1, BuildStatus.FAILURE));
                        });
                Future<Optional<PluginExecution>> start =
                    executor.submit(
                        () -> {
                            ready.countDown();
                            go.await(10, TimeUnit.SECONDS);
                            return messageCenter.startJob(start(b1));
                        });
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                go.countDown();
                failure.get(20, TimeUnit.SECONDS);
                boolean started = start.get(20, TimeUnit.SECONDS).isPresent();

                if (started) {
                    // B1 先启动：A1 失败时还有 Job 在运行，Stage 要等 B1 结束。
                    startedFirst++;
                    assertEquals(BuildStatus.RUNNING, statusOf(b1));
                    assertEquals(BuildStatus.RUNNING, statusOf(stage));
                    assertFalse(stageMessageExists(stage, BuildStatus.FAILURE));
                } else {
                    // A1 先失败：没有 Job 在运行，Stage 失败，B1 不再启动。
                    failedFirst++;
                    assertEquals(BuildStatus.PENDING, statusOf(b1));
                    assertEquals(BuildStatus.FAILURE, statusOf(stage));
                    assertTrue(stageMessageExists(stage, BuildStatus.FAILURE));
                }
            }
        }
        assertEquals(12, startedFirst + failedFirst);
    }

    private BuildStatus statusOf(StageBuild stageBuild) {
        return stageBuildDao.findById(stageBuild.getId()).orElseThrow().getStageStatus();
    }

    private BuildStatus statusOf(JobBuild jobBuild) {
        return jobBuildDao.findById(jobBuild.getId()).orElseThrow().getJobStatus();
    }

    private boolean stageMessageExists(StageBuild stageBuild, BuildStatus status) {
        return outboxEventDao
            .findByMessageUUID(BusinessMessageUUID.stage(stageBuild.getId(), 0, status))
            .isPresent();
    }

    private boolean jobStartMessageExists(JobBuild jobBuild) {
        return outboxEventDao
            .findByMessageUUID(BusinessMessageUUID.job(jobBuild.getId(), 0, BuildStatus.RUNNING))
            .isPresent();
    }

    private static TriggerJobMessage result(JobBuild jobBuild, BuildStatus status) {
        return new TriggerJobMessage()
            .setMessageUUID(BusinessMessageUUID.job(jobBuild.getId(), 0, status))
            .setJobBuildID(jobBuild.getId())
            .setExecutionAttempt(0)
            .setBuildStatus(status);
    }

    private static TriggerJobMessage start(JobBuild jobBuild) {
        return result(jobBuild, BuildStatus.RUNNING);
    }

    private static long randomID() {
        return ThreadLocalRandom.current().nextLong(1_000_000L, Long.MAX_VALUE);
    }

    /** 一个正在运行的 Stage Build，以及它对应的 Stage 配置。 */
    private StageBuild runningStage() {
        StageModel stageConfig =
            stageConfigDao.saveAndFlush(
                new StageModel()
                    .setPipeline_id(randomID())
                    .setStageOrder(0)
                    .setStageUUID(UUID.randomUUID().toString())
                    .setStageName("stage-failure-waits"));
        stageConfigs.add(stageConfig);
        StageBuild stageBuild =
            stageBuildDao.saveAndFlush(
                new StageBuild()
                    .setPipelineBuildID(randomID())
                    .setStageID(stageConfig.getId())
                    .setStageStatus(BuildStatus.RUNNING)
                    .setExecutionAttempt(0));
        stageBuilds.add(stageBuild);
        return stageBuild;
    }

    /** 在 Stage 的配置里登记一条按给定顺序串行执行的 Job Chain。 */
    private void chain(StageBuild stageBuild, long... jobConfigIDs) {
        List<JobRelation> relations = new ArrayList<>();
        for (int i = 0; i < jobConfigIDs.length; i++) {
            relations.add(
                new JobRelation()
                    .setPipelineID(0L)
                    .setStageID(stageBuild.getStageID())
                    .setJobID(jobConfigIDs[i])
                    .setPreviousJobID(i == 0 ? 0L : jobConfigIDs[i - 1])
                    .setNextJobID(i == jobConfigIDs.length - 1 ? 0L : jobConfigIDs[i + 1])
                    .setHeadJob(i == 0));
        }
        jobRelations.addAll(jobRelationDao.saveAllAndFlush(relations));
    }

    private JobBuild jobBuild(StageBuild stageBuild, long jobConfigID, BuildStatus status) {
        JobBuild jobBuild =
            jobBuildDao.saveAndFlush(
                new JobBuild()
                    .setJobID(jobConfigID)
                    .setStageBuildID(stageBuild.getId())
                    .setJobStatus(status)
                    .setExecutionAttempt(0));
        jobBuilds.add(jobBuild);
        return jobBuild;
    }

    /** 一个真实的 TEXT Job 配置：只有会被真正启动的 Job 才需要。 */
    private JobModel textJobConfig() {
        JobModel jobConfig =
            jobConfigDao.saveAndFlush(
                new JobModel()
                    .setJobUUID(UUID.randomUUID().toString())
                    .setJobName("stage-failure-waits")
                    .setStageID(randomID())
                    .setPluginType(PluginType.TEXT.name())
                    .setPluginID(0L)
                    .setPluginRaw("{}"));
        jobConfigs.add(jobConfig);
        return jobConfig;
    }

    private void pluginBuild(JobBuild jobBuild) {
        pluginBuilds.add(
            textPluginBuildDao.saveAndFlush(
                new TextPluginBuild()
                    .setPluginID(0L)
                    .setJobBuildID(jobBuild.getId())
                    .setTextPluginStatus(BuildStatus.PENDING)
                    .setExecutionAttempt(0)));
    }
}
