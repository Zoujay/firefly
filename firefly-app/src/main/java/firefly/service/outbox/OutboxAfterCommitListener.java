package firefly.service.outbox;

import jakarta.annotation.PreDestroy;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Starts the normal one-time Kafka send only after the MySQL transaction has committed. This is not
 * a recovery poller: if the application stops before or during the send, the durable Outbox state
 * is handled manually.
 *
 * <p>The send runs on its own virtual thread, not in this callback. Spring calls AFTER_COMMIT
 * listeners before it returns the committed transaction's connection and EntityManager to the pool,
 * so sending here would keep that connection for every Kafka round trip (up to the 10 second
 * acknowledgment wait per event, once for each event the transaction wrote). On the publishing
 * thread a connection is only taken for the short claim and result updates.
 *
 * <p>Events from one transaction may reach Kafka in any order. Only a Stage fanning out its parallel
 * Jobs writes more than one event per transaction, and those are independent of each other.
 */
@Slf4j
@Component
public class OutboxAfterCommitListener {

    private static final int SHUTDOWN_TIMEOUT_SECONDS = 30;

    private final ExecutorService publishExecutor =
        Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("outbox-publish-", 0).factory());

    @Autowired
    private OutboxPublisher outboxPublisher;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void publish(OutboxCreatedEvent event) {
        Long outboxID = event.outboxID();
        try {
            publishExecutor.execute(() -> publishOnce(outboxID));
        } catch (RejectedExecutionException exception) {
            log.error(
                "Failed to schedule Outbox event {}; it stays PENDING and requires a manual"
                    + " publish",
                outboxID,
                exception);
        }
    }

    private void publishOnce(Long outboxID) {
        try {
            outboxPublisher.publishOnce(outboxID);
        } catch (RuntimeException exception) {
            // publishOnce records send failures itself; this only catches a failed claim or
            // state update, which leaves the row PENDING or PUBLISHING for manual handling.
            log.error(
                "Failed to publish Outbox event {}; manual handling is required",
                outboxID,
                exception);
        }
    }

    @PreDestroy
    public void shutdownPublishExecutor() {
        publishExecutor.shutdown();
        try {
            if (!publishExecutor.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.warn(
                    "Outbox publishing did not finish within {} seconds; unfinished events stay"
                        + " PENDING or PUBLISHING and require manual handling",
                    SHUTDOWN_TIMEOUT_SECONDS);
                publishExecutor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            publishExecutor.shutdownNow();
        }
    }
}
