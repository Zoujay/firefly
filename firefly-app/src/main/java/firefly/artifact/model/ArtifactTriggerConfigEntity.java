package firefly.artifact.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * ARTIFACT 触发源的配置：流水线创建时选定的制品库，以及可选的上传名限定。
 *
 * <p>pipeline_config.origin_id 保存这张表的 id。一条流水线只有一行，创建后不能更换制品库。
 */
@Data
@Accessors(chain = true)
@Entity
@Table(name = "artifact_trigger_config")
public class ArtifactTriggerConfigEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "pipeline_id")
    private Long pipelineId;

    /** 制品库的 public_id，也就是制品库服务对外的标识，不是它的自增主键。 */
    @Column(name = "repository_id")
    private String repositoryId;

    /** 限定的上传名；空字符串表示不限定，执行时可以选制品库里的任意制品。 */
    @Column(name = "upload_name")
    private String uploadName;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
