package firefly.artifact.dao;

import firefly.artifact.model.ArtifactTriggerEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ArtifactTriggerDao extends JpaRepository<ArtifactTriggerEntity, Long> {

    Optional<ArtifactTriggerEntity> findByPipelineBuildId(Long pipelineBuildId);
}
