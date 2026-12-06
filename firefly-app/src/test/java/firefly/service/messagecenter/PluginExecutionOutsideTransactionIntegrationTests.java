package firefly.service.messagecenter;

import static firefly.constant.KafkaConfiguration.JOB_TOPIC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;

import firefly.bean.dto.message.TriggerJobMessage;
import firefly.bean.vo.response.KafkaMessageProcessingResponse;
import firefly.constant.BuildStatus;
import firefly.constant.MessageCategory;
import firefly.constant.MessageProcessingStatus;
import firefly.constant.PluginType;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.dao.jobconfig.IJobConfigDao;
import firefly.dao.outbox.IOutboxEventDao;
import firefly.dao.pluginbuild.ITextPluginBuildDao;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.model.job.JobBuild;
import firefly.model.job.JobModel;
import firefly.model.plugin.TextPluginBuild;
import firefly.model.stage.StageBuild;
import firefly.service.outbox.OutboxPublisher;
import firefly.service.pluginbuild.PluginExecution;
import firefly.service.pluginbuild.impl.TextPluginRunner;
import firefly.support.FireflyIntegrationTest;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

/**
 * 证明 Plugin 在 Job RUNNING 事务提交之后才运行：运行期间，工作线程不持有任何事务或池化连接，
 * Job 行既没有被锁住，也没有对其他会话隐藏。
 */
@FireflyIntegrationTest
class PluginExecutionOutsideTransactionIntegrationTests {

    @Autowired
    private KafkaMessageStore kafkaMessageStore;

    @Autowired
    private KafkaMessageProcessingCoordinator processingCoordinator;

    @Autowired
    private KafkaMessageProcessingTransaction processingTransaction;

    @Autowired
    private KafkaMessageStateService stateService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IJobConfigDao jobConfigDao;

    @Autowired
    private IStageBuildDao stageBuildDao;

    @Autowired
    private IJobBuildDao jobBuildDao;

    @Autowired
    private ITextPluginBuildDao textPluginBuildDao;

    @Autowired
    private IOutboxEventDao outboxEventDao;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private OutboxPublisher outboxPublisher;

    @MockitoSpyBean
    private TextPluginRunner textPluginRunner;

    private final List<Fixture> fixtures = new ArrayList<>();

    @AfterEach
    void deleteFixtures() {
        for (Fixture fixture : fixtures) {
            for (BuildStatus status : List.of(BuildStatus.SUCCESS, BuildStatus.FAILURE)) {
                outboxEventDao
                    .findByMessageUUID(pluginResultUUID(fixture, status))
                    .ifPresent(outboxEventDao::delete);
            }
            textPluginBuildDao.deleteById(fixture.pluginBuildID());
            jobBuildDao.deleteById(fixture.jobBuildID());
            stageBuildDao.deleteById(fixture.stageBuildID());
            jobConfigDao.deleteById(fixture.jobConfigID());
        }
    }

    @Test
    void runsThePluginWithNoConnectionHeldAndTheJobRowUnlocked() throws Exception {
        Fixture fixture = createPendingTextJob();
        TriggerJobMessage message = archiveJobRunning(fixture);
        AtomicReference<RunObservation> observed = new AtomicReference<>();
        doAnswer(
            invocation -> {
                observed.set(observeRun(fixture, message));
                return BuildStatus.SUCCESS;
            })
            .when(textPluginRunner)
            .run(any());

        assertTrue(processingCoordinator.process(MessageCategory.JOB, message.getMessageUUID()));

        RunObservation run = observed.get();
        assertNotNull(run, "the plugin runner was not called");
        assertFalse(run.transactionActive(), "plugin ran inside a transaction");
        assertTrue(run.nothingBoundToThread(), "a connection or EntityManager was bound");
        assertEquals(0, run.activeConnections(), "pooled connections were checked out");
        assertEquals("RUNNING", run.jobStatusSeenByAnotherSession());
        assertEquals(MessageProcessingStatus.PROCESSING, run.inboxStatusSeenByAnotherSession());

        assertEquals(
            MessageProcessingStatus.SUCCESS,
            stateService
                .getResponse(MessageCategory.JOB, message.getMessageUUID())
                .getProcessingStatus());
        assertTrue(
            outboxEventDao
                .findByMessageUUID(pluginResultUUID(fixture, BuildStatus.SUCCESS))
                .isPresent());
    }

    @Test
    void recordsAThrowingPluginAsAFailedBuild() throws Exception {
        Fixture fixture = createPendingTextJob();
        TriggerJobMessage message = archiveJobRunning(fixture);
        doThrow(new IllegalStateException("deploy failed"))
            .when(textPluginRunner)
            .run(any());

        assertTrue(processingCoordinator.process(MessageCategory.JOB, message.getMessageUUID()));

        assertEquals(
            MessageProcessingStatus.SUCCESS,
            stateService
                .getResponse(MessageCategory.JOB, message.getMessageUUID())
                .getProcessingStatus());
        assertTrue(
            outboxEventDao
                .findByMessageUUID(pluginResultUUID(fixture, BuildStatus.FAILURE))
                .isPresent());
        assertFalse(
            outboxEventDao
                .findByMessageUUID(pluginResultUUID(fixture, BuildStatus.SUCCESS))
                .isPresent());
    }

    @Test
    void retryRunsThePluginAgainAfterAnInterruptedRun() throws Exception {
        Fixture fixture = createPendingTextJob();
        TriggerJobMessage message = archiveJobRunning(fixture);

        // 第一个 processor 提交了 RUNNING 状态，随后在 Plugin 结果记录之前消失，
        // 就像进程崩溃后留下的局面。
        String crashedProcessor = UUID.randomUUID().toString();
        assertTrue(
            stateService.claim(MessageCategory.JOB, message.getMessageUUID(), crashedProcessor));
        Optional<PluginExecution> started =
            processingTransaction.process(
                MessageCategory.JOB, message.getMessageUUID(), crashedProcessor);
        assertTrue(started.isPresent());
        assertEquals(
            BuildStatus.RUNNING,
            jobBuildDao.findById(fixture.jobBuildID()).orElseThrow().getJobStatus());
        assertTrue(
            stateService.resetProcessing(
                MessageCategory.JOB,
                message.getMessageUUID(),
                crashedProcessor,
                "process stopped during plugin run"));

        assertTrue(processingCoordinator.process(MessageCategory.JOB, message.getMessageUUID()));

        KafkaMessageProcessingResponse result =
            stateService.getResponse(MessageCategory.JOB, message.getMessageUUID());
        assertEquals(MessageProcessingStatus.SUCCESS, result.getProcessingStatus());
        assertEquals(2, result.getProcessingAttempt());
        assertEquals(
            BuildStatus.RUNNING,
            textPluginBuildDao
                .findById(fixture.pluginBuildID())
                .orElseThrow()
                .getTextPluginStatus());
        assertTrue(
            outboxEventDao
                .findByMessageUUID(pluginResultUUID(fixture, BuildStatus.SUCCESS))
                .isPresent());
        verify(textPluginRunner, times(1))
            .run(
                new PluginExecution(
                    PluginType.TEXT, fixture.pluginBuildID(), fixture.jobBuildID(), 0));
    }

    /** 在工作线程上从 Plugin 内部执行；各项探测使用另一个线程。 */
    private RunObservation observeRun(Fixture fixture, TriggerJobMessage message)
        throws Exception {
        boolean transactionActive = TransactionSynchronizationManager.isActualTransactionActive();
        boolean nothingBound = TransactionSynchronizationManager.getResourceMap().isEmpty();
        int activeConnections = awaitNoActiveConnections();

        TransactionTemplate otherSession = new TransactionTemplate(transactionManager);
        String jobStatus =
            CompletableFuture.supplyAsync(
                    () ->
                        otherSession.execute(
                            status ->
                                jdbcTemplate.queryForObject(
                                    "select job_status from job_build where id = ?"
                                        + " for update nowait",
                                    String.class,
                                    fixture.jobBuildID())))
                .get(10, TimeUnit.SECONDS);
        MessageProcessingStatus inboxStatus =
            CompletableFuture.supplyAsync(
                    () ->
                        stateService
                            .getRequired(MessageCategory.JOB, message.getMessageUUID())
                            .getProcessingStatus())
                .get(10, TimeUnit.SECONDS);
        return new RunObservation(
            transactionActive, nothingBound, activeConnections, jobStatus, inboxStatus);
    }

    /**
     * 短暂等待，直到连接池报告没有被借出的连接。后台任务可能会短暂借用一个连接；而被 Plugin
     * 运行占用的连接永远不会归还。
     */
    private int awaitNoActiveConnections() throws Exception {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        int active = hikari.getHikariPoolMXBean().getActiveConnections();
        while (active != 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
            active = hikari.getHikariPoolMXBean().getActiveConnections();
        }
        return active;
    }

    private Fixture createPendingTextJob() {
        JobModel jobConfig =
            jobConfigDao.saveAndFlush(
                new JobModel()
                    .setJobUUID(UUID.randomUUID().toString())
                    .setJobName("plugin-connection-test")
                    .setStageID(ThreadLocalRandom.current().nextLong(1_000_000L, Long.MAX_VALUE))
                    .setPluginType(PluginType.TEXT.name())
                    .setPluginID(0L)
                    .setPluginRaw("{}"));
        // 启动 Job 前要先锁住它所在的 Stage 行，所以 Stage 必须存在并且正在运行。
        StageBuild stageBuild =
            stageBuildDao.saveAndFlush(
                new StageBuild()
                    .setPipelineBuildID(
                        ThreadLocalRandom.current().nextLong(1_000_000L, Long.MAX_VALUE))
                    .setStageID(jobConfig.getStageID())
                    .setStageStatus(BuildStatus.RUNNING)
                    .setExecutionAttempt(0));
        JobBuild jobBuild =
            jobBuildDao.saveAndFlush(
                new JobBuild()
                    .setJobID(jobConfig.getId())
                    .setStageBuildID(stageBuild.getId())
                    .setJobStatus(BuildStatus.PENDING)
                    .setExecutionAttempt(0));
        TextPluginBuild pluginBuild =
            textPluginBuildDao.saveAndFlush(
                new TextPluginBuild()
                    .setPluginID(0L)
                    .setJobBuildID(jobBuild.getId())
                    .setTextPluginStatus(BuildStatus.PENDING)
                    .setExecutionAttempt(0));
        Fixture fixture =
            new Fixture(
                jobConfig.getId(), stageBuild.getId(), jobBuild.getId(), pluginBuild.getId());
        fixtures.add(fixture);
        return fixture;
    }

    private TriggerJobMessage archiveJobRunning(Fixture fixture) throws Exception {
        TriggerJobMessage message =
            new TriggerJobMessage()
                .setMessageUUID(
                    BusinessMessageUUID.job(fixture.jobBuildID(), 0, BuildStatus.RUNNING))
                .setJobBuildID(fixture.jobBuildID())
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.RUNNING);
        kafkaMessageStore.saveJobMessages(
            List.of(
                new ConsumerRecord<>(
                    JOB_TOPIC,
                    0,
                    fixture.jobBuildID(),
                    message.getMessageUUID(),
                    objectMapper.writeValueAsString(message))));
        return message;
    }

    private static String pluginResultUUID(Fixture fixture, BuildStatus status) {
        return BusinessMessageUUID.plugin(PluginType.TEXT, fixture.pluginBuildID(), 0, status);
    }

    private record Fixture(
        Long jobConfigID, Long stageBuildID, Long jobBuildID, Long pluginBuildID) {

    }

    private record RunObservation(
        boolean transactionActive,
        boolean nothingBoundToThread,
        int activeConnections,
        String jobStatusSeenByAnotherSession,
        MessageProcessingStatus inboxStatusSeenByAnotherSession) {

    }
}
