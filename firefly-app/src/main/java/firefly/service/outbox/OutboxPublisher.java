package firefly.service.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class OutboxPublisher {

    @Autowired
    private OutboxStateService stateService;

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 只执行一次发布尝试；刻意不设循环、调度器或数据库轮询器。正常写入在提交后调用这里一次，
     * 而 PENDING/FAILED 记录则通过人工管理接口重试。
     *
     * <p>状态流转为 PENDING/FAILED -> PUBLISHING -> SENT 或 FAILED。进程在发送期间崩溃会让
     * 记录停在 PUBLISHING，管理员先检查 Kafka，把它重置为 FAILED，然后再显式重试。
     */
    public boolean publishOnce(Long outboxID) {
        String publisherID = UUID.randomUUID().toString();
        Optional<OutboxPublishTask> claimed = stateService.claim(outboxID, publisherID);
        if (claimed.isEmpty()) {
            return false;
        }

        OutboxPublishTask task = claimed.get();
        try {
            JsonNode payload = objectMapper.readTree(task.payload());
            kafkaTemplate.send(task.topic(), task.messageKey(), payload).get(10, TimeUnit.SECONDS);
            if (!stateService.markSent(task.id(), task.publisherID())) {
                log.error(
                    "Kafka sent Outbox event {}, but PUBLISHING -> SENT "
                        + "did not match; manual verification is required",
                    task.id());
                return false;
            }
            return true;
        } catch (Exception exception) {
            stateService.markFailed(task.id(), task.publisherID(), exception);
            log.error(
                "Failed to publish Outbox event {}; manual retry is required",
                task.id(),
                exception);
            return false;
        }
    }
}
