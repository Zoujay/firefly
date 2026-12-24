-- 面向已有 Firefly 安装的只进不退迁移脚本：给执行（pipeline_build）、阶段执行（stage_build）和
-- 任务执行（job_build）加上时间列，并为控制台用到的列表查询加索引。
-- created_at 是触发时间；started_at、finished_at 是当前这一轮开始运行和结束的时间，重试时重新记。
-- 时间都是 UTC。已有的执行：created_at 能从触发记录补的补上，其余保持 NULL。
-- 新环境使用 v1.sql，其中已经包含这些列和索引，不需要执行本脚本。
-- 只执行一次，并在外部记录脚本的校验和（checksum）。

ALTER TABLE `firefly`.`pipeline_build`
    ADD COLUMN `created_at`  DATETIME(6) NULL AFTER `execution_attempt`,
    ADD COLUMN `started_at`  DATETIME(6) NULL AFTER `created_at`,
    ADD COLUMN `finished_at` DATETIME(6) NULL AFTER `started_at`,
    ADD INDEX `idx_pipeline_build_status` (`pipeline_status`),
    ADD INDEX `idx_pipeline_build_pipeline_status` (`pipeline_id`, `pipeline_status`),
    ADD INDEX `idx_pipeline_build_created` (`created_at`, `pipeline_status`);

ALTER TABLE `firefly`.`stage_build`
    ADD COLUMN `started_at`  DATETIME(6) NULL AFTER `execution_attempt`,
    ADD COLUMN `finished_at` DATETIME(6) NULL AFTER `started_at`;

ALTER TABLE `firefly`.`job_build`
    ADD COLUMN `started_at`  DATETIME(6) NULL AFTER `execution_attempt`,
    ADD COLUMN `finished_at` DATETIME(6) NULL AFTER `started_at`;

ALTER TABLE `firefly`.`job_config`
    ADD INDEX `idx_job_config_stage` (`stage_id`);

ALTER TABLE `firefly`.`artifact_trigger`
    ADD INDEX `idx_artifact_trigger_artifact` (`repository_id`, `artifact_name`, `pipeline_build_id`);

-- 补触发时间：制品库和 GitHub 来源的执行各有一条触发记录，它的 created_at 就是触发时间（UTC）。
-- GitHub 触发记录的 created_at 是 Webhook 送达的时间；送达后由恢复任务（GitHubDeliveryRecoveryScheduler）
-- 重新处理的那些，执行其实建得更晚，补上的时间会早一些。
-- 旧版 VOLCANO 来源的触发记录不知道属于哪一次执行，这些执行的 created_at 保持 NULL。
UPDATE `firefly`.`pipeline_build`
SET `created_at` = (SELECT t.`created_at` FROM `firefly`.`artifact_trigger` t
                    WHERE t.`pipeline_build_id` = `pipeline_build`.`id`)
WHERE `created_at` IS NULL
  AND `id` IN (SELECT `pipeline_build_id` FROM `firefly`.`artifact_trigger`);

UPDATE `firefly`.`pipeline_build`
SET `created_at` = (SELECT t.`created_at` FROM `firefly`.`github_trigger` t
                    WHERE t.`pipeline_build_id` = `pipeline_build`.`id`)
WHERE `created_at` IS NULL
  AND `id` IN (SELECT g.`pipeline_build_id` FROM `firefly`.`github_trigger` g
               WHERE g.`pipeline_build_id` IS NOT NULL AND g.`created_at` IS NOT NULL);
