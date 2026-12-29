package firefly.dao.jobconfig;

import firefly.model.job.JobModel;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface IJobConfigDao extends JpaRepository<JobModel, Long> {

    @Query("select j from JobModel j where j.jobUUID = ?1")
    Optional<JobModel> getJobModelByUUID(String jobUUID);

    @Query("select j from JobModel j where j.stageID = ?1")
    List<JobModel> getJobModelsByStageID(Long stageID);

    /** 这些 Stage 的全部 Job，不排序。走 idx_job_config_stage。 */
    @Query("select j from JobModel j where j.stageID in :stageIds")
    List<JobModel> findAllByStages(@Param("stageIds") Collection<Long> stageIds);

    /**
     * 这些 Stage 里每个 Job 的 Stage ID 和插件类型，用来数 Job。只读这两列，不读 plugin_raw：
     * 那里面有部署脚本，列表的每一页都读它没有必要。
     *
     * @return 每行是 [stageID, pluginType]
     */
    @Query("select j.stageID, j.pluginType from JobModel j where j.stageID in :stageIds")
    List<Object[]> findStageIdAndPluginTypeByStages(@Param("stageIds") Collection<Long> stageIds);
}
