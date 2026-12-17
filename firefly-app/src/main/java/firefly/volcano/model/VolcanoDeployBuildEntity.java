package firefly.volcano.model;

import firefly.constant.BuildStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 一次部署的记录。一个部署 Job 每次尝试一行，executionAttempt 最大的那一行是当前的。
 *
 * <p>每一行只插入一次，之后只能用 VolcanoDeployBuildDao 里按列的条件更新修改，<b>不要</b>改了
 * 实体再 save()，也不要在事务里修改查出来的实体：那会把读到的整行写回去，可能冲掉另一次执行刚写入
 * 的 phase 和 invocationName，"命令最多发送一次"就不成立了。
 *
 * <p>时间都是 UTC。
 */
@Data
@Accessors(chain = true)
@Entity
@Table(name = "volcano_deploy_build")
public class VolcanoDeployBuildEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /** volcano_deploy_config.id。 */
    @Column(name = "plugin_id")
    private Long pluginId;

    @Column(name = "job_build_id")
    private Long jobBuildId;

    @Column(name = "pipeline_build_id")
    private Long pipelineBuildId;

    /** 框架状态，含义与 text_plugin_build.text_plugin_status 相同；只在消息事务里更新。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "volcano_deploy_status")
    private BuildStatus status;

    @Column(name = "execution_attempt")
    private Integer executionAttempt = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "phase")
    private DeployPhase phase;

    /** 结论：SUCCESS 或 FAILURE。phase 不是 FINISHED 时是空字符串。 */
    @Column(name = "result")
    private String result = "";

    /** 云助手里的作业名称，发送命令之前写入；null 表示还没有尝试发送。 */
    @Column(name = "invocation_name")
    private String invocationName;

    @Column(name = "invocation_id")
    private String invocationId = "";

    /** 目标机上的发布目录名。 */
    @Column(name = "release_id")
    private String releaseId = "";

    @Column(name = "exit_code")
    private Integer exitCode;

    @Column(name = "error_code")
    private String errorCode = "";

    @Column(name = "error_message")
    private String errorMessage = "";

    @Column(name = "provider_error_code")
    private String providerErrorCode = "";

    @Column(name = "provider_error_message")
    private String providerErrorMessage = "";

    /** RunCommand 那次调用的 RequestId，拿得到时才有。 */
    @Column(name = "provider_request_id")
    private String providerRequestId = "";

    /** 脱敏、截断之后的命令输出。 */
    @ToString.Exclude
    @Column(name = "command_output")
    private String commandOutput;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "dispatch_started_at")
    private LocalDateTime dispatchStartedAt;

    @Column(name = "invoked_at")
    private LocalDateTime invokedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
