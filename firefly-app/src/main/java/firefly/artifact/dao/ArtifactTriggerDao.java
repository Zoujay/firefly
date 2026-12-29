package firefly.artifact.dao;

import firefly.artifact.model.ArtifactTriggerEntity;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ArtifactTriggerDao extends JpaRepository<ArtifactTriggerEntity, Long> {

    Optional<ArtifactTriggerEntity> findByPipelineBuildId(Long pipelineBuildId);

    /** 这些构建的制品快照；不是 ARTIFACT 的构建没有。 */
    List<ArtifactTriggerEntity> findByPipelineBuildIdIn(Collection<Long> pipelineBuildIds);

    /**
     * 用过这个制品的构建，新的在前。制品名区分大小写。走 idx_artifact_trigger_artifact，同一个制品的
     * 构建在索引里已经按 pipeline_build_id 排好，不用回表。
     *
     * @param limit 最多返回多少个
     */
    @Query(
        """
            select a.pipelineBuildId from ArtifactTriggerEntity a
            where a.repositoryId = :repositoryId
              and a.artifactName = :artifactName
            order by a.pipelineBuildId desc
            """)
    List<Long> findPipelineBuildIdsByArtifact(
        @Param("repositoryId") String repositoryId,
        @Param("artifactName") String artifactName,
        Limit limit);
}
