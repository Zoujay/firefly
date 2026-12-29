package firefly.volcano.dao;

import firefly.volcano.model.VolcanoDeployConfigEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface VolcanoDeployConfigDao extends JpaRepository<VolcanoDeployConfigEntity, Long> {

    /** 这些 Job 的部署配置；不是部署 Job 的没有。 */
    List<VolcanoDeployConfigEntity> findByJobConfigIdIn(Collection<Long> jobConfigIds);
}
