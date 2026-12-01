package firefly.service.messagecenter;

import static firefly.constant.KafkaConfiguration.JOB_TOPIC;
import static firefly.constant.KafkaConfiguration.PIPELINE_TOPIC;
import static firefly.constant.KafkaConfiguration.PLUGIN_TOPIC;
import static firefly.constant.KafkaConfiguration.STAGE_TOPIC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.bean.dto.message.TriggerPipelineMessage;
import firefly.constant.BuildStatus;
import firefly.dao.message.IInvalidKafkaMessageDao;
import firefly.dao.message.IPipelineMessageDao;
import firefly.model.message.InvalidKafkaMessage;
import firefly.support.MySqlTestcontainersConfiguration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 通过真实的 Listener 接线证明：一批消息里有一条无法归档时，同一批里的正常消息仍会写入 Inbox，
 * 无法归档的那条被记录到 invalid_kafka_message。
 *
 * <p>修复之前，这样的一批会在重试耗尽后被 Spring Kafka 整批丢弃并提交 offset，
 * 正常消息既不在 Inbox 里，也不会再被投递。
 */
@SpringBootTest(
    properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.consumer.auto-offset-reset=earliest",
        "spring.kafka.consumer.group-id=firefly-invalid-message-${random.uuid}"
    })
@Import(MySqlTestcontainersConfiguration.class)
@EmbeddedKafka(
    partitions = 1,
    topics = {PIPELINE_TOPIC, STAGE_TOPIC, JOB_TOPIC, PLUGIN_TOPIC},
    bootstrapServersProperty = "spring.kafka.bootstrap-servers")
class InvalidKafkaMessageListenerIntegrationTests {

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Autowired
    private IPipelineMessageDao pipelineMessageDao;

    @Autowired
    private IInvalidKafkaMessageDao invalidKafkaMessageDao;

    @MockitoBean
    private MessageCenter messageCenter;

    @Test
    void archivesTheValidMessageOfABatchThatContainsAnInvalidOne() throws Exception {
        TriggerPipelineMessage valid =
            new TriggerPipelineMessage()
                .setMessageUUID(UUID.randomUUID().toString())
                .setPipelineID(1L)
                .setPipelineBuildID(9_999_960L)
                .setBuildStatus(BuildStatus.RUNNING);

        // Listener 启动之前两条记录都已经写入 Kafka，所以它们会在同一批里被拉取。
        long invalidOffset =
            kafkaTemplate
                .send(PIPELINE_TOPIC, "invalid-key", Map.of("note", "no business UUID"))
                .get(10, TimeUnit.SECONDS)
                .getRecordMetadata()
                .offset();
        kafkaTemplate.send(PIPELINE_TOPIC, "valid-key", valid).get(10, TimeUnit.SECONDS);
        listenerRegistry.start();

        assertTrue(
            awaitArchived(valid.getMessageUUID()),
            "the valid message was not archived to the Inbox");
        InvalidKafkaMessage invalid =
            invalidKafkaMessageDao
                .findByTopicAndKafkaPartitionAndKafkaOffset(PIPELINE_TOPIC, 0, invalidOffset)
                .orElseThrow();
        assertEquals("invalid-key", invalid.getMessageKey());
        assertEquals("{\"note\":\"no business UUID\"}", invalid.getPayload());
        assertEquals("messageUUID is missing", invalid.getReason());
    }

    private boolean awaitArchived(String messageUUID) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            if (pipelineMessageDao.findByMessageUUID(messageUUID).isPresent()) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }
}
