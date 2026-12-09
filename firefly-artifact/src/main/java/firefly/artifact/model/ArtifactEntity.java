package firefly.artifact.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 制品：制品库里的一个文件，由"制品库 + 制品名"唯一确定。
 *
 * <p>一行对应一个制品名。行只在上传成功之后写入或更新，所以表里没有"上传中"的制品。表里没有
 * 对象 Key：它由制品库名和制品名拼出来。
 */
@Getter
@Setter
@Accessors(chain = true)
@Entity
@Table(name = "artifact")
public class ArtifactEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /** 制品库的自增主键（不是 public_id）。 */
    @Column(name = "repository_id", nullable = false, updatable = false)
    private Long repositoryId;

    @Column(name = "artifact_name", nullable = false, updatable = false)
    private String artifactName;

    @Column(name = "upload_name", nullable = false, updatable = false)
    private String uploadName;

    @Column(name = "version", nullable = false, updatable = false)
    private String version;

    /** 不带开头的点，.tar.gz 记为 tar.gz；GOLANG 库的二进制没有扩展名，记为空字符串。 */
    @Column(name = "extension", nullable = false, updatable = false)
    private String extension = "";

    /** 由 version 得出，单独保存是为了判断和查询时不必再解析版本号。 */
    @Column(name = "is_snapshot", nullable = false, updatable = false)
    private boolean snapshot;

    /*
     * 下面六列描述当前内容。覆盖 SNAPSHOT 时一起更新，旧值不保留；
     * 正式版本的这几列写入后不再变化。
     */

    /** Bucket 未开启版本控制时为空字符串。 */
    @Column(name = "object_version_id", nullable = false)
    private String objectVersionId = "";

    @Column(name = "object_etag", nullable = false)
    private String objectEtag;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    /** 64 位小写十六进制，由制品库服务在上传时算出。 */
    @Column(name = "sha256", nullable = false)
    private String sha256;

    /** 在有身份来源之前写空字符串。 */
    @Column(name = "uploaded_by", nullable = false)
    private String uploadedBy = "";

    /** 当前内容的上传时间（UTC）。排序和"最近 N 个"用的都是它。 */
    @Column(name = "uploaded_at", nullable = false)
    private LocalDateTime uploadedAt;

    /** 这个制品名第一次上传的时间（UTC）。 */
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** UTC。 */
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
