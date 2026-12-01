package firefly.service.messagecenter;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.util.List;

/**
 * 一批 Kafka 消息的归档结果。
 *
 * @param newMessages 新写入 Inbox、需要处理的消息
 * @param duplicateCount 业务 UUID 已经存在（包括同一批内重复）而没有再次写入的消息数
 * @param invalidCount 无法归档、被跳过并记录到 invalid_kafka_message 的消息数
 */
public record KafkaMessageSaveResult(
    List<ConsumerRecord<String, String>> newMessages, int duplicateCount, int invalidCount) {

    public KafkaMessageSaveResult {
        newMessages = List.copyOf(newMessages);
    }
}
