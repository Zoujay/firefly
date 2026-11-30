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
 * 在 MySQL 事务提交之后，才发起那一次正常的 Kafka 发送。这不是用于恢复的轮询器：如果应用在发送前或
 * 发送过程中停止，持久化的 Outbox 状态由人工处理。
 *
 * <p>发送在独立的虚拟线程上执行，而不是在这个回调里执行。Spring 调用 AFTER_COMMIT 监听器时，还没有把
 * 已提交事务的连接和 EntityManager 归还连接池，如果在这里发送，每次 Kafka 往返都会占着这个连接
 * （每个事件最多等待 10 秒确认，事务写入了几个事件就要等几次）。发布线程只在短暂的领取和结果更新时
 * 占用连接。
 *
 * <p>同一个事务写入的事件到达 Kafka 的顺序不固定。只有 Stage 派发并行 Job 时，一个事务才会写入多个
 * 事件，而这些事件彼此独立。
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
            // publishOnce 会自己记录发送失败；这里只兜住领取或状态更新失败的情况，
            // 此时这一行停在 PENDING 或 PUBLISHING，需要人工处理。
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
