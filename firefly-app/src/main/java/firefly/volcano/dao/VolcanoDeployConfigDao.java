package firefly.volcano.dao;

import firefly.volcano.model.VolcanoDeployConfigEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface VolcanoDeployConfigDao extends JpaRepository<VolcanoDeployConfigEntity, Long> {

}
