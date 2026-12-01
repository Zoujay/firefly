package firefly.service.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.bean.dto.message.KafkaBusinessMessage;
import firefly.dao.outbox.IOutboxEventDao;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 把下游 Kafka 事件写入 Outbox。
 *
 * <p>{@link Propagation#MANDATORY} 表示这个方法不会开启新事务：必须已经存在事务，否则 Spring
 * 会立即抛出异常。这一点在这里至关重要，因为业务状态变更和 Outbox 插入必须一起提交或一起回滚。
 * 使用 REQUIRES_NEW 或不使用事务，都会重新造成 Outbox 本来要消除的那个 MySQL/Kafka 一致性缺口。
 */
@Service
public class OutboxService {

    @Autowired
    private IOutboxEventDao outboxEventDao;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String topic, KafkaBusinessMessage message) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException(
                "Cannot serialize Outbox message " + message.getMessageUUID(), exception);
        }

        int inserted =
            outboxEventDao.insertIfAbsent(
                message.getMessageUUID(),
                topic,
                BusinessMessageKey.from(message),
                message.getClass().getName(),
                payload);
        if (inserted == 1) {
            Long outboxID =
                outboxEventDao
                    .findIDByMessageUUID(message.getMessageUUID())
                    .orElseThrow(
                        () ->
                            new IllegalStateException(
                                "Outbox event was inserted but cannot be found:"
                                    + " "
                                    + message.getMessageUUID()));
            /*
             * 这个事件在当前事务内发布。它的监听器在 AFTER_COMMIT 阶段运行，
             * 所以一旦回滚，既不会留下 Outbox 行，也不会尝试发送 Kafka。
             */
            applicationEventPublisher.publishEvent(new OutboxCreatedEvent(outboxID));
        }
    }
}
