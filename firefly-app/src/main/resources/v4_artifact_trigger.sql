-- 面向已有 Firefly 安装的只进不退迁移脚本：新增 ARTIFACT 触发源用到的两张表。
-- artifact_trigger_config 记录流水线创建时选定的制品库（repository_id 是制品库服务里制品库的
-- public_id）和可选的上传名限定；artifact_trigger 记录每次构建所选制品的快照。
-- 新环境使用 v1.sql，其中已经包含这两张表，不需要执行本脚本。
-- 只执行一次，并在外部记录脚本的校验和（checksum）。

CREATE TABLE `firefly`.`artifact_trigger_config`
(
    `id`            BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `pipeline_id`   BIGINT(20)   NOT NULL,
    `repository_id` VARCHAR(64)  NOT NULL,
    `upload_name`   VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    `created_at`    DATETIME(6)  NOT NULL,
    `updated_at`    DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_trigger_config_pipeline` (`pipeline_id`)
);

CREATE TABLE `firefly`.`artifact_trigger`
(
    `id`                BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `pipeline_id`       BIGINT(20)   NOT NULL,
    `pipeline_build_id` BIGINT(20)   NOT NULL,
    `repository_id`     VARCHAR(64)  NOT NULL,
    `repository_name`   VARCHAR(64)  NOT NULL,
    `artifact_name`     VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `upload_name`       VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version`           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `extension`         VARCHAR(16)  NOT NULL DEFAULT '',
    `is_snapshot`       TINYINT(1)   NOT NULL,
    `size_bytes`        BIGINT       NOT NULL,
    `sha256`            CHAR(64)     NOT NULL,
    `uploaded_at`       DATETIME(6)  NOT NULL,
    `selected_by`       VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`        DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_trigger_pipeline_build` (`pipeline_build_id`),
    INDEX `idx_artifact_trigger_pipeline` (`pipeline_id`)
);
