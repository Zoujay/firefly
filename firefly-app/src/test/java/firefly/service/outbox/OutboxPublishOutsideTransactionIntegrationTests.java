package firefly.service.outbox;

import static firefly.constant.KafkaConfiguration.STAGE_TOPIC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

import com.zaxxer.hikari.HikariDataSource;

import firefly.bean.dto.message.TriggerStageMessage;
import firefly.constant.BuildStatus;
import firefly.constant.OutboxStatus;
import firefly.dao.outbox.IOutboxEventDao;
import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

/**
 * Proves that the after-commit Kafka send does not run on the committing thread: the business
 * transaction returns its connection before Kafka acknowledges, and the publishing thread holds no
 * connection while it waits.
 */
@FireflyIntegrationTest
class OutboxPublishOutsideTransactionIntegrationTests {

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private IOutboxEventDao outboxEventDao;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private DataSource dataSource;

    @MockitoBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    private final List<String> messageUUIDs = new ArrayList<>();

    @AfterEach
    void deleteOutboxEvents() {
        for (String messageUUID : messageUUIDs) {
            outboxEventDao.findByMessageUUID(messageUUID).ifPresent(outboxEventDao::delete);
        }
    }

    @Test
    void sendsAfterTheCommittingThreadHasReturnedItsConnection() throws Exception {
        TriggerStageMessage message = message();
        CountDownLatch sendStarted = new CountDownLatch(1);
        CountDownLatch releaseSend = new CountDownLatch(1);
        CountDownLatch sendObserved = new CountDownLatch(1);
        AtomicReference<SendObservation> observed = new AtomicReference<>();
        doAnswer(
            invocation -> {
                sendStarted.countDown();
                // Holds the send open, as a slow Kafka acknowledgment would, until the
                // committing thread has finished its transaction.
                boolean released = releaseSend.await(5, TimeUnit.SECONDS);
                observed.set(observeSend(released));
                sendObserved.countDown();
                return CompletableFuture.completedFuture(null);
            })
            .when(kafkaTemplate)
            .send(anyString(), anyString(), any());

        Thread committingThread = Thread.currentThread();
        transactionTemplate.executeWithoutResult(
            status -> outboxService.enqueue(STAGE_TOPIC, message));

        assertTrue(sendStarted.await(5, TimeUnit.SECONDS), "the event was not sent");
        releaseSend.countDown();
        assertTrue(sendObserved.await(5, TimeUnit.SECONDS));

        SendObservation send = observed.get();
        assertNotNull(send);
        assertTrue(send.released(), "the commit waited for the Kafka send");
        assertNotEquals(committingThread, send.thread(), "sent on the committing thread");
        assertFalse(send.transactionActive(), "sent inside a transaction");
        assertTrue(send.nothingBoundToThread(), "a connection or EntityManager was bound");
        assertEquals(0, send.activeConnections(), "pooled connections were checked out");
        awaitStatus(message.getMessageUUID(), OutboxStatus.SENT);
    }

    @Test
    void publishesEveryEventWrittenByOneTransaction() throws Exception {
        doReturn(CompletableFuture.completedFuture((SendResult<String, Object>) null))
            .when(kafkaTemplate)
            .send(anyString(), anyString(), any());
        List<TriggerStageMessage> messages = List.of(message(), message(), message());

        transactionTemplate.executeWithoutResult(
            status -> messages.forEach(message -> outboxService.enqueue(STAGE_TOPIC, message)));

        for (TriggerStageMessage message : messages) {
            awaitStatus(message.getMessageUUID(), OutboxStatus.SENT);
        }
    }

    private SendObservation observeSend(boolean released) {
        return new SendObservation(
            released,
            Thread.currentThread(),
            TransactionSynchronizationManager.isActualTransactionActive(),
            TransactionSynchronizationManager.getResourceMap().isEmpty()
                && !TransactionSynchronizationManager.isSynchronizationActive(),
            activeConnections());
    }

    private int activeConnections() {
        try {
            return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean()
                .getActiveConnections();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private void awaitStatus(String messageUUID, OutboxStatus expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        OutboxStatus status = null;
        while (System.nanoTime() < deadline) {
            status = outboxEventDao.findByMessageUUID(messageUUID).orElseThrow().getPublishStatus();
            if (status == expected) {
                return;
            }
            Thread.sleep(20);
        }
        assertEquals(expected, status, "Outbox status of " + messageUUID);
    }

    private TriggerStageMessage message() {
        TriggerStageMessage message =
            new TriggerStageMessage()
                .setMessageUUID(UUID.randomUUID().toString())
                .setStageBuildID(11L)
                .setBuildStatus(BuildStatus.RUNNING)
                .setExecutionAttempt(0);
        messageUUIDs.add(message.getMessageUUID());
        return message;
    }

    private record SendObservation(
        boolean released,
        Thread thread,
        boolean transactionActive,
        boolean nothingBoundToThread,
        int activeConnections) {
    }
}
