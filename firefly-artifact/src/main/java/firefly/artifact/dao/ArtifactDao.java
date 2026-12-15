package firefly.artifact.dao;

import firefly.artifact.model.ArtifactEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 制品索引的查询。
 *
 * <p>"最近"的顺序在所有查询里都一样：按当前内容的上传时间倒序，时间相同时按 id 倒序。带不带
 * 上传名过滤各写一个方法，而不是写成"参数为空就不过滤"，这样两种情况都能用上各自的索引。
 */
@Repository
public interface ArtifactDao extends JpaRepository<ArtifactEntity, Long> {

    Optional<ArtifactEntity> findByRepositoryIdAndArtifactName(
        Long repositoryId, String artifactName);

    boolean existsByRepositoryId(Long repositoryId);

    long countByRepositoryId(Long repositoryId);

    long countByRepositoryIdAndUploadName(Long repositoryId, String uploadName);

    @Query(
        """
            select a from ArtifactEntity a
            where a.repositoryId = :repositoryId
            order by a.uploadedAt desc, a.id desc
            limit :limit offset :offset
            """)
    List<ArtifactEntity> findRecent(
        @Param("repositoryId") Long repositoryId,
        @Param("offset") int offset,
        @Param("limit") int limit);

    @Query(
        """
            select a from ArtifactEntity a
            where a.repositoryId = :repositoryId
              and a.uploadName = :uploadName
            order by a.uploadedAt desc, a.id desc
            limit :limit offset :offset
            """)
    List<ArtifactEntity> findRecentByUploadName(
        @Param("repositoryId") Long repositoryId,
        @Param("uploadName") String uploadName,
        @Param("offset") int offset,
        @Param("limit") int limit);

    /** 制品库里的制品数量，数到 limit 个为止。 */
    @Query(
        value =
            """
                select count(*) from (
                    select 1 from artifact
                    where repository_id = :repositoryId
                    limit :limit
                ) scoped
                """,
        nativeQuery = true)
    long countUpTo(@Param("repositoryId") Long repositoryId, @Param("limit") int limit);

    /** 制品库里某个上传名的制品数量，数到 limit 个为止。 */
    @Query(
        value =
            """
                select count(*) from (
                    select 1 from artifact
                    where repository_id = :repositoryId
                      and upload_name = :uploadName
                    limit :limit
                ) scoped
                """,
        nativeQuery = true)
    long countUpToByUploadName(
        @Param("repositoryId") Long repositoryId,
        @Param("uploadName") String uploadName,
        @Param("limit") int limit);

    /**
     * 制品库里比给定制品更新的制品数量，数到 limit 个为止。
     *
     * <p>"更新"指 uploaded_at 更晚，或者相同而 id 更大；条件写成"不早于，并且更晚或 id 更大"
     * 是为了让 uploaded_at 的范围条件能用上索引。结果达到 limit，说明给定的制品已经不在最近
     * limit 个之内。查询带 LIMIT，代价不随制品库里的制品总数增长。
     */
    @Query(
        value =
            """
                select count(*) from (
                    select 1 from artifact
                    where repository_id = :repositoryId
                      and uploaded_at >= :uploadedAt
                      and (uploaded_at > :uploadedAt or id > :id)
                    limit :limit
                ) newer
                """,
        nativeQuery = true)
    long countNewer(
        @Param("repositoryId") Long repositoryId,
        @Param("uploadedAt") LocalDateTime uploadedAt,
        @Param("id") Long id,
        @Param("limit") int limit);

    /** 同 {@link #countNewer}，但只在给定的上传名里数。 */
    @Query(
        value =
            """
                select count(*) from (
                    select 1 from artifact
                    where repository_id = :repositoryId
                      and upload_name = :uploadName
                      and uploaded_at >= :uploadedAt
                      and (uploaded_at > :uploadedAt or id > :id)
                    limit :limit
                ) newer
                """,
        nativeQuery = true)
    long countNewerByUploadName(
        @Param("repositoryId") Long repositoryId,
        @Param("uploadName") String uploadName,
        @Param("uploadedAt") LocalDateTime uploadedAt,
        @Param("id") Long id,
        @Param("limit") int limit);
}
