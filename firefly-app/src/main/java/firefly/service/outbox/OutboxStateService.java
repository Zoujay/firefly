package firefly.service.outbox;

import static firefly.constant.PersistenceDefaults.UNSET_TIME;

import firefly.bean.vo.response.OutboxEventResponse;
import firefly.constant.OutboxStatus;
import firefly.dao.outbox.IOutboxEventDao;
import firefly.model.outbox.OutboxEvent;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class OutboxStateService {

    @Autowired
    private IOutboxEventDao outboxEventDao;

    /**
     * 在独立事务中原子地完成 PENDING/FAILED -> PUBLISHING。只有条件更新影响到一行的调用方
     * 才能发送该事件，从而防止人工发送与提交后发送并发进行。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<OutboxPublishTask> claim(Long outboxID, String publisherID) {
        int updated =
            outboxEventDao.claimForPublishing(
                outboxID,
                List.of(OutboxStatus.PENDING, OutboxStatus.FAILED),
                OutboxStatus.PUBLISHING,
                publisherID,
                LocalDateTime.now(),
                UNSET_TIME,
                StringUtils.EMPTY);
        if (updated != 1) {
            return Optional.empty();
        }
        OutboxEvent event = getRequired(outboxID);
        return Optional.of(
            new OutboxPublishTask(
                event.getId(),
                event.getTopic(),
                event.getMessageKey(),
                event.getPayload(),
                publisherID));
    }

    /**
     * 完成正常的 PUBLISHING -> SENT 流转。匹配 publisher ID，
     * 可以防止旧的 worker 完成较新的一次尝试。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markSent(Long outboxID, String publisherID) {
        return outboxEventDao.markSent(
            outboxID,
            OutboxStatus.PUBLISHING,
            OutboxStatus.SENT,
            publisherID,
            LocalDateTime.now(),
            StringUtils.EMPTY)
            == 1;
    }

    /**
     * 在 Kafka 报告错误后持久化 PUBLISHING -> FAILED。这里的 FAILED 是自动流程中的终态；
     * 任何重试都由管理员显式发起。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markFailed(Long outboxID, String publisherID, Exception exception) {
        String error =
            StringUtils.left(
                StringUtils.defaultIfBlank(
                    exception.getMessage(), exception.getClass().getName()),
                2048);
        return outboxEventDao.markFailed(
            outboxID,
            OutboxStatus.PUBLISHING,
            OutboxStatus.FAILED,
            publisherID,
            LocalDateTime.now(),
            error)
            == 1;
    }

    /**
     * 在管理员确认其发布者已不再活动之后，把被遗弃的 PUBLISHING 行转为 FAILED。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean resetPublishing(Long outboxID, String expectedPublisherID, String reason) {
        String error = StringUtils.left(StringUtils.defaultIfBlank(reason, "MANUAL_RESET"), 2048);
        return outboxEventDao.markFailed(
            outboxID,
            OutboxStatus.PUBLISHING,
            OutboxStatus.FAILED,
            expectedPublisherID,
            LocalDateTime.now(),
            error)
            == 1;
    }

    @Transactional(readOnly = true)
    public OutboxEvent getRequired(Long outboxID) {
        return outboxEventDao
            .findById(outboxID)
            .orElseThrow(() -> new OutboxEventNotFoundException(outboxID));
    }

    @Transactional(readOnly = true)
    public OutboxEventResponse getResponse(Long outboxID) {
        return OutboxEventResponse.from(getRequired(outboxID));
    }

    @Transactional(readOnly = true)
    public Page<OutboxEventResponse> getResponses(OutboxStatus status, Pageable pageable) {
        return outboxEventDao
            .findByPublishStatusOrderByCreatedAtAsc(status, pageable)
            .map(OutboxEventResponse::from);
    }
}
