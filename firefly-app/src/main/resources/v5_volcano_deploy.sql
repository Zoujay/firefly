-- 面向已有 Firefly 安装的只进不退迁移脚本：新增 VOLCANO_DEPLOY 部署插件用到的两张表。
-- volcano_deploy_config 记录部署 Job 的配置（目标实例、应用名、部署脚本等）；volcano_deploy_build
-- 记录每一次部署，一个部署 Job 每次尝试一行。它们与没有代码使用的 volcano_config、旧的 VOLCANO
-- 触发源的 volcano_engine 和 volcano_trigger 都没有关系。
-- 新环境使用 v1.sql，其中已经包含这两张表，不需要执行本脚本。
-- 只执行一次，并在外部记录脚本的校验和（checksum）。

CREATE TABLE `firefly`.`volcano_deploy_config`
(
    `id`              BIGINT(20)  NOT NULL AUTO_INCREMENT,
    `job_config_id`   BIGINT(20)  NOT NULL,
    `instance_id`     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `app_name`        VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `run_as`          VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `timeout_seconds` INT         NOT NULL,
    `deploy_script`   TEXT        NOT NULL,
    `created_at`      DATETIME(6) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_volcano_deploy_config_job` (`job_config_id`)
);

CREATE TABLE `firefly`.`volcano_deploy_build`
(
    `id`                     BIGINT(20)    NOT NULL AUTO_INCREMENT,
    `plugin_id`              BIGINT(20)    NOT NULL,
    `job_build_id`           BIGINT(20)    NOT NULL,
    `pipeline_build_id`      BIGINT(20)    NOT NULL,
    `volcano_deploy_status`  VARCHAR(64)   NOT NULL,
    `execution_attempt`      INT           NOT NULL DEFAULT 0,
    `phase`                  VARCHAR(16)   NOT NULL,
    `result`                 VARCHAR(16)   NOT NULL DEFAULT '',
    `invocation_name`        VARCHAR(64)   CHARACTER SET ascii COLLATE ascii_bin NULL,
    `invocation_id`          VARCHAR(64)   NOT NULL DEFAULT '',
    `release_id`             VARCHAR(40)   NOT NULL DEFAULT '',
    `exit_code`              INT           NULL,
    `error_code`             VARCHAR(64)   NOT NULL DEFAULT '',
    `error_message`          VARCHAR(1024) NOT NULL DEFAULT '',
    `provider_error_code`    VARCHAR(128)  NOT NULL DEFAULT '',
    `provider_error_message` VARCHAR(1024) NOT NULL DEFAULT '',
    `provider_request_id`    VARCHAR(128)  NOT NULL DEFAULT '',
    `command_output`         TEXT          NULL,
    `created_at`             DATETIME(6)   NOT NULL,
    `dispatch_started_at`    DATETIME(6)   NULL,
    `invoked_at`             DATETIME(6)   NULL,
    `finished_at`            DATETIME(6)   NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_volcano_deploy_build_job` (`job_build_id`, `execution_attempt`),
    UNIQUE INDEX `uidx_volcano_deploy_build_invocation` (`invocation_name`),
    INDEX `idx_volcano_deploy_build_pipeline` (`pipeline_build_id`),
    INDEX `idx_volcano_deploy_build_plugin` (`plugin_id`)
);
