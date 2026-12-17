package firefly.volcano.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 部署 Job 的配置，一个 Job 一行，创建流水线时写入，之后不变。
 *
 * <p>runAs 和 timeoutSeconds 是补上默认值之后的结果，以后修改默认值不影响已有的流水线。这里没有
 * 凭据、地域和制品来源：前两项是服务的配置，制品由触发源决定。
 */
@Data
@Accessors(chain = true)
@Entity
@Table(name = "volcano_deploy_config")
public class VolcanoDeployConfigEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "job_config_id")
    private Long jobConfigId;

    @Column(name = "instance_id")
    private String instanceId;

    @Column(name = "app_name")
    private String appName;

    /** 目标机上执行命令的用户。 */
    @Column(name = "run_as")
    private String runAs;

    /** 整条命令的超时。执行时如果超过当前的 max-timeout，按 max-timeout 计算。 */
    @Column(name = "timeout_seconds")
    private Integer timeoutSeconds;

    @ToString.Exclude
    @Column(name = "deploy_script")
    private String deployScript;

    /** UTC。 */
    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
