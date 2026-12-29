package firefly.dao.jobbuild;

import firefly.constant.BuildStatus;
import firefly.model.job.JobBuild;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface IJobBuildDao extends JpaRepository<JobBuild, Long> {

    @Query("select j from JobBuild as j where j.stageBuildID = ?1")
    List<JobBuild> getJobBuildsByStageBuildID(Long stageBuildID);

    /** 这些 Stage 构建里的全部 Job 构建，不排序。 */
    @Query("select j from JobBuild j where j.stageBuildID in :stageBuildIds")
    List<JobBuild> findAllByStageBuilds(@Param("stageBuildIds") Collection<Long> stageBuildIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from JobBuild as j where j.stageBuildID = :stageBuildID")
    List<JobBuild> getJobBuildsByStageBuildIDForUpdate(@Param("stageBuildID") Long stageBuildID);

    /**
     * Job 开始运行：PENDING → RUNNING，写下开始时间 now。处理被中断的 Job 已经是 RUNNING，重新运行时
     * 这里更新不到行，开始时间保留第一次的。
     *
     * @return 更新到的行数；Job 不是 PENDING，或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update JobBuild j
            set j.jobStatus = firefly.constant.BuildStatus.RUNNING,
                j.startedAt = :now
            where j.id = :jobBuildID
              and j.executionAttempt = :executionAttempt
              and j.jobStatus = firefly.constant.BuildStatus.PENDING
            """)
    int startJobBuild(
        @Param("jobBuildID") Long jobBuildID,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    /**
     * Job 结束：RUNNING → 终态 status，写下结束时间 now。
     *
     * @return 更新到的行数；Job 不是 RUNNING，或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update JobBuild j
            set j.jobStatus = :status,
                j.finishedAt = :now
            where j.id = :jobBuildID
              and j.executionAttempt = :executionAttempt
              and j.jobStatus = firefly.constant.BuildStatus.RUNNING
            """)
    int finishJobBuild(
        @Param("jobBuildID") Long jobBuildID,
        @Param("status") BuildStatus status,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    @Query(
        "select j from JobBuild as j where j.jobID = ?1 and j.stageBuildID = ?2 order by j.id"
            + " desc limit 1")
    Optional<JobBuild> getJobBuildByJobConfigIDAndStageBuildID(Long jobConfigID, Long stageBuildID);
}
