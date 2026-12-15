package firefly.artifact.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 制品库：对应 TOS 中一个 Bucket 下以制品库名命名的目录。
 *
 * <p>名称、类型和 Bucket 新建后不可变。表里没有凭据和 Region，它们来自配置文件。
 */
@Getter
@Setter
@Accessors(chain = true)
@Entity
@Table(name = "artifact_repository")
public class ArtifactRepositoryEntity {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STORAGE_TYPE_TOS = "TOS";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /** 对外的标识。流水线服务用它引用制品库，不使用自增主键。 */
    @Column(name = "public_id", nullable = false, updatable = false)
    private String publicId;

    /** 在制品库服务内唯一，同时是这个库在 Bucket 里的目录名。 */
    @Column(name = "repository_name", nullable = false, updatable = false)
    private String repositoryName;

    @Column(name = "description", nullable = false)
    private String description = "";

    @Enumerated(EnumType.STRING)
    @Column(name = "repository_type", nullable = false, updatable = false)
    private ArtifactRepositoryType repositoryType;

    /** 目前只有 TOS；保留这一列只是为以后留位置。 */
    @Column(name = "storage_type", nullable = false, updatable = false)
    private String storageType = STORAGE_TYPE_TOS;

    @Column(name = "bucket_name", nullable = false, updatable = false)
    private String bucketName;

    @Column(name = "status", nullable = false)
    private String status = STATUS_ACTIVE;

    /** 在有身份来源之前写空字符串。 */
    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy = "";

    /** UTC。 */
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** UTC。 */
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }
}
