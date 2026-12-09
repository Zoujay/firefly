package firefly.artifact.model;

import firefly.model.trigger.BaseTriggerEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * ARTIFACT 触发源的触发记录，也是这次构建的制品快照：所选制品在触发那一刻的名称、大小、SHA-256
 * 和上传时间。
 *
 * <p>一次构建只有一条。快照绑定的是 Pipeline Build，不是某一次执行尝试，所以重试使用同一份快照。
 * 这里没有 Bucket、对象 Key 和 ETag：流水线服务不访问 TOS，部署时凭"制品库 + 制品名 + SHA-256"
 * 向制品库服务取下载地址。
 */
@EqualsAndHashCode(callSuper = true)
@Data
@Accessors(chain = true)
@Entity
@Table(name = "artifact_trigger")
public class ArtifactTriggerEntity extends BaseTriggerEntity {

    @Column(name = "pipeline_id")
    private Long pipelineId;

    @Column(name = "pipeline_build_id")
    private Long pipelineBuildId;

    /** 制品库的 public_id。 */
    @Column(name = "repository_id")
    private String repositoryId;

    @Column(name = "repository_name")
    private String repositoryName;

    @Column(name = "artifact_name")
    private String artifactName;

    @Column(name = "upload_name")
    private String uploadName;

    @Column(name = "version")
    private String version;

    /** 不带开头的点；没有扩展名（GOLANG 库的二进制）时是空字符串。 */
    @Column(name = "extension")
    private String extension;

    @Column(name = "is_snapshot")
    private Boolean snapshot;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "sha256")
    private String sha256;

    /** 所选内容的上传时间，UTC。 */
    @Column(name = "uploaded_at")
    private LocalDateTime uploadedAt;

    /** 有身份来源之前写空字符串。 */
    @Column(name = "selected_by")
    private String selectedBy;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
