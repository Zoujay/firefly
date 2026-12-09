-- 制品库服务（firefly-artifact）的完整表结构，新安装时执行。
-- 这两张表属于制品库服务自己的库 firefly_artifact，可以和流水线服务的库 firefly 放在同一个
-- MySQL 实例上。两个库之间没有外键，也不做跨库查询。
-- 全部字段 NOT NULL，时间按 UTC 保存。

-- 制品库：对应 TOS 中一个 Bucket 下以制品库名命名的目录。
-- repository_name 同时是这个库在 Bucket 里的目录名，新建后不能修改。
-- 表里没有凭据和 Region：它们来自配置文件，对所有制品库都一样。
CREATE TABLE `firefly_artifact`.`artifact_repository`
(
    `id`              BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `public_id`       VARCHAR(64)  NOT NULL,
    `repository_name` VARCHAR(64)  NOT NULL,
    `description`     VARCHAR(512) NOT NULL DEFAULT '',
    `repository_type` VARCHAR(32)  NOT NULL,
    `storage_type`    VARCHAR(32)  NOT NULL DEFAULT 'TOS',
    `bucket_name`     VARCHAR(255) NOT NULL,
    `status`          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    `created_by`      VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`      DATETIME(6)  NOT NULL,
    `updated_at`      DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_repository_public` (`public_id`),
    UNIQUE INDEX `uidx_artifact_repository_name` (`repository_name`)
);


-- 制品：一行对应一个制品名，只在上传成功之后写入或更新。
-- artifact_name、upload_name、version 使用区分大小写的 ASCII 排序规则：MySQL 默认排序规则
-- 不区分大小写，会让 App 和 app 在唯一索引里相等，而它们在 TOS 中是两个不同的 Key。
-- object_version_id、object_etag、size_bytes、sha256、uploaded_by、uploaded_at 描述当前内容，
-- 覆盖 SNAPSHOT 时一起更新。表里没有对象 Key：它由制品库名和制品名拼出来。
CREATE TABLE `firefly_artifact`.`artifact`
(
    `id`                BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `repository_id`     BIGINT(20)   NOT NULL,
    `artifact_name`     VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `upload_name`       VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version`           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `extension`         VARCHAR(16)  NOT NULL DEFAULT '',
    `is_snapshot`       TINYINT(1)   NOT NULL,
    `object_version_id` VARCHAR(512) NOT NULL DEFAULT '',
    `object_etag`       VARCHAR(512) NOT NULL,
    `size_bytes`        BIGINT       NOT NULL,
    `sha256`            CHAR(64)     NOT NULL,
    `uploaded_by`       VARCHAR(128) NOT NULL DEFAULT '',
    `uploaded_at`       DATETIME(6)  NOT NULL,
    `created_at`        DATETIME(6)  NOT NULL,
    `updated_at`        DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_name` (`repository_id`, `artifact_name`),
    INDEX `idx_artifact_recent` (`repository_id`, `uploaded_at`),
    INDEX `idx_artifact_upload_name` (`repository_id`, `upload_name`, `uploaded_at`)
);
