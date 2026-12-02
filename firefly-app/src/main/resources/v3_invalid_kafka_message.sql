-- 面向已有 Firefly 安装的只进不退迁移脚本：新增 invalid_kafka_message 表。
-- 这张表记录无法写入 Inbox 的 Kafka 消息（不是合法 JSON、不是 JSON 对象，或缺少合法的
-- messageUUID）。新环境使用 v1.sql，其中已经包含这张表，不需要执行本脚本。
-- 只执行一次，并在外部记录脚本的校验和（checksum）。

CREATE TABLE `firefly`.`invalid_kafka_message`
(
    `id`              BIGINT(20)    NOT NULL AUTO_INCREMENT,
    `topic`           VARCHAR(249)  NOT NULL,
    `kafka_partition` INT           NOT NULL,
    `kafka_offset`    BIGINT        NOT NULL,
    `message_key`     VARCHAR(512)  NOT NULL DEFAULT '',
    `payload`         LONGTEXT      NOT NULL,
    `reason`          VARCHAR(2048) NOT NULL DEFAULT '',
    `received_at`     DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_invalid_kafka_message_position` (`topic`, `kafka_partition`, `kafka_offset`),
    INDEX        `idx_invalid_kafka_message_received_at` (`received_at`, `id`)
);
