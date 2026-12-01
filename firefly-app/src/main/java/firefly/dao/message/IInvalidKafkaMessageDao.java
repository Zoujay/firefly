package firefly.dao.message;

import firefly.model.message.InvalidKafkaMessage;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface IInvalidKafkaMessageDao extends JpaRepository<InvalidKafkaMessage, Long> {

    /**
     * 按 Kafka 位置只记录一次。同一条消息被重新投递时 MySQL 返回 0，不会产生重复记录，
     * 也不会让调用方的事务失败。
     */
    @Modifying
    @Query(
        value =
            """
                INSERT IGNORE INTO invalid_kafka_message
                    (topic, kafka_partition, kafka_offset, message_key, payload, reason)
                VALUES
                    (:topic, :kafkaPartition, :kafkaOffset, :messageKey, :payload, :reason)
                """,
        nativeQuery = true)
    int insertIfAbsent(
        @Param("topic") String topic,
        @Param("kafkaPartition") Integer kafkaPartition,
        @Param("kafkaOffset") Long kafkaOffset,
        @Param("messageKey") String messageKey,
        @Param("payload") String payload,
        @Param("reason") String reason);

    Optional<InvalidKafkaMessage> findByTopicAndKafkaPartitionAndKafkaOffset(
        String topic, Integer kafkaPartition, Long kafkaOffset);
}
