package firefly.service.messagecenter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.dao.message.IInvalidKafkaMessageDao;
import firefly.dao.message.IJobMessageDao;
import firefly.dao.message.IPipelineMessageDao;
import firefly.dao.message.IPluginMessageDao;
import firefly.dao.message.IStageMessageDao;

import lombok.extern.slf4j.Slf4j;

import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
public class KafkaMessageStore {

    private static final int MAX_MESSAGE_KEY_LENGTH = 512;
    private static final int MAX_REASON_LENGTH = 2048;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IInvalidKafkaMessageDao invalidKafkaMessageDao;

    @Autowired
    private IPipelineMessageDao pipelineMessageDao;

    @Autowired
    private IStageMessageDao stageMessageDao;

    @Autowired
    private IJobMessageDao jobMessageDao;

    @Autowired
    private IPluginMessageDao pluginMessageDao;

    @Transactional
    public KafkaMessageSaveResult savePipelineMessages(
        List<ConsumerRecord<String, String>> messages) {
        return saveMessages(messages, pipelineMessageDao::insertIfAbsent);
    }

    @Transactional
    public KafkaMessageSaveResult saveStageMessages(List<ConsumerRecord<String, String>> messages) {
        return saveMessages(messages, stageMessageDao::insertIfAbsent);
    }

    @Transactional
    public KafkaMessageSaveResult saveJobMessages(List<ConsumerRecord<String, String>> messages) {
        return saveMessages(messages, jobMessageDao::insertIfAbsent);
    }

    @Transactional
    public KafkaMessageSaveResult savePluginMessages(
        List<ConsumerRecord<String, String>> messages) {
        return saveMessages(messages, pluginMessageDao::insertIfAbsent);
    }

    private KafkaMessageSaveResult saveMessages(
        List<ConsumerRecord<String, String>> messages, MessageInserter inserter) {
        if (messages.isEmpty()) {
            return new KafkaMessageSaveResult(List.of(), 0, 0);
        }

        Map<String, ConsumerRecord<String, String>> uniqueMessages = new LinkedHashMap<>();
        int invalidCount = 0;
        for (ConsumerRecord<String, String> message : messages) {
            String messageUUID;
            try {
                messageUUID = extractMessageUUID(message);
            } catch (InvalidKafkaMessageException exception) {
                // 这条消息重试多少次都不会变得合法。如果让它抛出去，整批的事务都会回滚，
                // 同一批里的正常消息也无法归档，所以只跳过它自己，并留下记录。
                recordInvalidMessage(message, exception);
                invalidCount++;
                continue;
            }
            uniqueMessages.putIfAbsent(messageUUID, message);
        }

        List<ConsumerRecord<String, String>> newMessages = new ArrayList<>();
        for (Map.Entry<String, ConsumerRecord<String, String>> entry : uniqueMessages.entrySet()) {
            ConsumerRecord<String, String> message = entry.getValue();
            int inserted =
                inserter.insertIfAbsent(
                    entry.getKey(),
                    message.topic(),
                    message.partition(),
                    message.offset(),
                    message.key() == null ? StringUtils.EMPTY : message.key(),
                    message.value());
            if (inserted == 1) {
                newMessages.add(message);
            }
        }

        return new KafkaMessageSaveResult(
            newMessages, messages.size() - newMessages.size() - invalidCount, invalidCount);
    }

    /**
     * 把无法归档的消息写入 invalid_kafka_message，与同一批的 Inbox 写入在同一个事务中提交。
     * 同一个 Kafka 位置只记录一次，所以这一批被重新投递时不会产生重复记录。
     */
    private void recordInvalidMessage(
        ConsumerRecord<String, String> message, InvalidKafkaMessageException exception) {
        invalidKafkaMessageDao.insertIfAbsent(
            message.topic(),
            message.partition(),
            message.offset(),
            StringUtils.left(StringUtils.defaultString(message.key()), MAX_MESSAGE_KEY_LENGTH),
            StringUtils.defaultString(message.value()),
            StringUtils.left(exception.getReason(), MAX_REASON_LENGTH));
        log.error(
            "Skipped invalid Kafka message at {}-{}@{}: {}; it is recorded in"
                + " invalid_kafka_message",
            message.topic(),
            message.partition(),
            message.offset(),
            exception.getReason());
    }

    String extractMessageUUID(ConsumerRecord<String, String> message) {
        String payload = message.value();
        if (payload == null) {
            throw invalidMessage(message, "payload is null", null);
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (JsonProcessingException exception) {
            throw invalidMessage(message, "payload is not valid JSON", exception);
        }
        if (root == null || !root.isObject()) {
            throw invalidMessage(message, "payload is not a JSON object", null);
        }

        JsonNode messageUUID = root.get("messageUUID");
        if (messageUUID == null || messageUUID.isNull() || !messageUUID.isTextual()) {
            throw invalidMessage(message, "messageUUID is missing", null);
        }

        String uuid = messageUUID.textValue();
        try {
            UUID.fromString(uuid);
            return uuid;
        } catch (IllegalArgumentException exception) {
            throw invalidMessage(message, "messageUUID is not a valid UUID", exception);
        }
    }

    private InvalidKafkaMessageException invalidMessage(
        ConsumerRecord<String, String> message, String reason, Exception cause) {
        String description =
            "Invalid Kafka business message at "
                + message.topic()
                + "-"
                + message.partition()
                + "@"
                + message.offset()
                + ": "
                + reason;
        return new InvalidKafkaMessageException(description, reason, cause);
    }

    @FunctionalInterface
    private interface MessageInserter {

        int insertIfAbsent(
            String messageUUID,
            String topic,
            Integer kafkaPartition,
            Long kafkaOffset,
            String messageKey,
            String payload);
    }
}
