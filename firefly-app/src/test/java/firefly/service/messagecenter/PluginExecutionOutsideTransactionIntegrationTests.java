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
import firefly.model.job.JobBuild;
import firefly.model.job.JobModel;
import firefly.model.plugin.TextPluginBuild;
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
 * Proves that a plugin runs after the Job RUNNING transaction has committed: while it runs, the
 * worker thread holds no transaction or pooled connection, and the Job row is neither locked nor
 * hidden from other sessions.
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

        // The first processor commits the RUNNING state and then disappears before the plugin
        // result is recorded, as a crash would leave it.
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

    /** Runs on the worker thread from inside the plugin; the probes use another thread. */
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
     * Waits briefly for the pool to report no checked-out connections. A background task may borrow
     * one for a moment; a connection held by the plugin run would never come back.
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
        JobBuild jobBuild =
            jobBuildDao.saveAndFlush(
                new JobBuild()
                    .setJobID(jobConfig.getId())
                    .setStageBuildID(
                        ThreadLocalRandom.current().nextLong(1_000_000L, Long.MAX_VALUE))
                    .setJobStatus(BuildStatus.PENDING)
                    .setExecutionAttempt(0));
        TextPluginBuild pluginBuild =
            textPluginBuildDao.saveAndFlush(
                new TextPluginBuild()
                    .setPluginID(0L)
                    .setJobBuildID(jobBuild.getId())
                    .setTextPluginStatus(BuildStatus.PENDING)
                    .setExecutionAttempt(0));
        Fixture fixture = new Fixture(jobConfig.getId(), jobBuild.getId(), pluginBuild.getId());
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

    private record Fixture(Long jobConfigID, Long jobBuildID, Long pluginBuildID) {

    }

    private record RunObservation(
        boolean transactionActive,
        boolean nothingBoundToThread,
        int activeConnections,
        String jobStatusSeenByAnotherSession,
        MessageProcessingStatus inboxStatusSeenByAnotherSession) {

    }
}
