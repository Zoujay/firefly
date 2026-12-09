package firefly.artifact.dao;

import firefly.artifact.model.ArtifactTriggerConfigEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ArtifactTriggerConfigDao
    extends JpaRepository<ArtifactTriggerConfigEntity, Long> {

    Optional<ArtifactTriggerConfigEntity> findByPipelineId(Long pipelineId);
}
