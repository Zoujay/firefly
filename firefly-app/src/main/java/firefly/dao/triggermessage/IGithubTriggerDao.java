package firefly.dao.triggermessage;

import firefly.model.trigger.GithubTriggerEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface IGithubTriggerDao extends JpaRepository<GithubTriggerEntity, Long> {

    /**
     * 这些构建的 GitHub 触发记录。手动执行 GitHub 流水线也有一行，它的 deliveryId 是 null；只有
     * Webhook 触发的才有 deliveryId。
     */
    List<GithubTriggerEntity> findByPipelineBuildIdIn(Collection<Long> pipelineBuildIds);
}
