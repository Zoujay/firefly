package firefly.artifact.dao;

import firefly.artifact.model.ArtifactTriggerConfigEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ArtifactTriggerConfigDao
    extends JpaRepository<ArtifactTriggerConfigEntity, Long> {

    Optional<ArtifactTriggerConfigEntity> findByPipelineId(Long pipelineId);

    /** 这些流水线的制品库配置；不是 ARTIFACT 的流水线没有。 */
    List<ArtifactTriggerConfigEntity> findByPipelineIdIn(Collection<Long> pipelineIds);
}
