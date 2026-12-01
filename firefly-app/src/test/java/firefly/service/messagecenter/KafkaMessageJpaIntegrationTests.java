package firefly.service.messagecenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.constant.BuildStatus;
import firefly.dao.message.IInvalidKafkaMessageDao;
import firefly.dao.message.IPipelineMessageDao;
import firefly.model.message.InvalidKafkaMessage;
import firefly.support.FireflyIntegrationTest;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.concurrent.Executors;

@FireflyIntegrationTest
class KafkaMessageJpaIntegrationTests {

    @Autowired
    private KafkaMessageStore kafkaMessageStore;

    @Autowired
    private IPipelineMessageDao pipelineMessageDao;

    @Autowired
    private IInvalidKafkaMessageDao invalidKafkaMessageDao;

    @Test
    void recordsInvalidMessagesAndStillArchivesTheRestOfTheBatch() {
        String messageUUID = BusinessMessageUUID.pipeline(9_999_997L, 0, BuildStatus.RUNNING);
        String oversizedKey = "k".repeat(600);
        List<ConsumerRecord<String, String>> batch =
            List.of(
                new ConsumerRecord<>("pipeline_message", 0, 9_999_971L, oversizedKey, "not json"),
                new ConsumerRecord<>(
                    "pipeline_message",
                    0,
                    9_999_972L,
                    messageUUID,
                    "{\"messageUUID\":\"" + messageUUID + "\"}"),
                new ConsumerRecord<>("pipeline_message", 0, 9_999_973L, null, null));

        KafkaMessageSaveResult result = kafkaMessageStore.savePipelineMessages(batch);

        assertEquals(List.of(batch.get(1)), result.newMessages());
        assertEquals(0, result.duplicateCount());
        assertEquals(2, result.invalidCount());
        assertEquals(1, pipelineMessageDao.countByMessageUUID(messageUUID));

        InvalidKafkaMessage notJson =
            invalidKafkaMessageDao
                .findByTopicAndKafkaPartitionAndKafkaOffset("pipeline_message", 0, 9_999_971L)
                .orElseThrow();
        assertEquals("not json", notJson.getPayload());
        assertEquals("payload is not valid JSON", notJson.getReason());
        assertEquals("k".repeat(512), notJson.getMessageKey());
        assertNotNull(notJson.getReceivedAt());

        InvalidKafkaMessage nullPayload =
            invalidKafkaMessageDao
                .findByTopicAndKafkaPartitionAndKafkaOffset("pipeline_message", 0, 9_999_973L)
                .orElseThrow();
        assertEquals("", nullPayload.getPayload());
        assertEquals("", nullPayload.getMessageKey());
        assertEquals("payload is null", nullPayload.getReason());
    }

    @Test
    void recordsARedeliveredInvalidMessageOnlyOnce() {
        ConsumerRecord<String, String> invalid =
            new ConsumerRecord<>("pipeline_message", 0, 9_999_961L, null, "{}");

        KafkaMessageSaveResult first = kafkaMessageStore.savePipelineMessages(List.of(invalid));
        KafkaMessageSaveResult redelivered =
            kafkaMessageStore.savePipelineMessages(List.of(invalid));

        assertEquals(1, first.invalidCount());
        assertEquals(1, redelivered.invalidCount());
        // 第二次保存没有因为唯一索引而失败；这个查询在出现两条记录时会抛出异常。
        assertTrue(
            invalidKafkaMessageDao
                .findByTopicAndKafkaPartitionAndKafkaOffset("pipeline_message", 0, 9_999_961L)
                .isPresent());
    }

    @Test
    void savesTheSameBusinessUUIDOnlyOnceAcrossDifferentKafkaOffsets() {
        String messageUUID = BusinessMessageUUID.pipeline(9_999_999L, 0, BuildStatus.RUNNING);
        String payload = "{\"messageUUID\":\"" + messageUUID + "\"}";

        KafkaMessageSaveResult firstResult =
            kafkaMessageStore.savePipelineMessages(
                List.of(
                    new ConsumerRecord<>(
                        "pipeline_message", 0, 9_999_991L, messageUUID, payload)));
        KafkaMessageSaveResult duplicateResult =
            kafkaMessageStore.savePipelineMessages(
                List.of(
                    new ConsumerRecord<>(
                        "pipeline_message", 0, 9_999_992L, messageUUID, payload)));

        assertEquals(1, firstResult.newMessages().size());
        assertEquals(0, duplicateResult.newMessages().size());
        assertEquals(1, duplicateResult.duplicateCount());
        assertEquals(1, pipelineMessageDao.countByMessageUUID(messageUUID));
    }

    @Test
    void onlyOneConcurrentInsertCanClaimTheSameBusinessUUID() throws Exception {
        String messageUUID = BusinessMessageUUID.pipeline(9_999_998L, 0, BuildStatus.RUNNING);
        String payload = "{\"messageUUID\":\"" + messageUUID + "\"}";
        ConsumerRecord<String, String> first =
            new ConsumerRecord<>("pipeline_message", 0, 9_999_981L, messageUUID, payload);
        ConsumerRecord<String, String> second =
            new ConsumerRecord<>("pipeline_message", 0, 9_999_982L, messageUUID, payload);

        KafkaMessageSaveResult firstResult;
        KafkaMessageSaveResult secondResult;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstTask =
                executor.submit(() -> kafkaMessageStore.savePipelineMessages(List.of(first)));
            var secondTask =
                executor.submit(() -> kafkaMessageStore.savePipelineMessages(List.of(second)));
            firstResult = firstTask.get();
            secondResult = secondTask.get();
        }

        assertEquals(1, firstResult.newMessages().size() + secondResult.newMessages().size());
        assertEquals(1, firstResult.duplicateCount() + secondResult.duplicateCount());
        assertEquals(1, pipelineMessageDao.countByMessageUUID(messageUUID));
    }
}
