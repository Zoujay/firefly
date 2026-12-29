package firefly.dao.stagebuild;

import firefly.constant.BuildStatus;
import firefly.model.stage.StageBuild;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface IStageBuildDao extends JpaRepository<StageBuild, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
            select s from StageBuild s
            where s.id = :stageBuildID
              and s.executionAttempt = :executionAttempt
            """)
    Optional<StageBuild> findForUpdate(
        @Param("stageBuildID") Long stageBuildID,
        @Param("executionAttempt") Integer executionAttempt);

    @Query(
        """
            select s from StageBuild as s, StageModel as c
            where s.pipelineBuildID = ?1 and s.stageID = c.id
            order by c.stageOrder asc
            """)
    List<StageBuild> getStageBuildByPipelineBuildID(Long pipelineBuildID);

    /** 一次执行的全部 Stage 构建，不排序，也不关联 stage_config。 */
    @Query("select s from StageBuild s where s.pipelineBuildID = :pipelineBuildId")
    List<StageBuild> findAllByPipelineBuild(@Param("pipelineBuildId") Long pipelineBuildId);

    /**
     * Stage 开始运行：改成 RUNNING。startedAt 只在还没有值时写入，同一条消息再处理一次时保留第一次的时间。
     *
     * @return 更新到的行数；Stage 构建不存在或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update StageBuild s
            set s.stageStatus = firefly.constant.BuildStatus.RUNNING,
                s.startedAt = coalesce(s.startedAt, :now)
            where s.id = :stageBuildID
              and s.executionAttempt = :executionAttempt
            """)
    int markStageBuildRunning(
        @Param("stageBuildID") Long stageBuildID,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    /**
     * Stage 终态消息再写一次终态。Stage 真正结束的时间已经由 {@link #transitionStageBuildStatus} 写下，
     * 这里只在 finishedAt 还没有值时才写，不会覆盖它。
     *
     * @return 更新到的行数，状态和时间都没有变化时也是 1（MySQL Connector/J 默认返回匹配到的行数）；
     *     Stage 构建不存在或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update StageBuild s
            set s.stageStatus = :status,
                s.finishedAt = coalesce(s.finishedAt, :now)
            where s.id = :id
              and s.executionAttempt = :executionAttempt
            """)
    int markStageBuildFinished(
        @Param("status") BuildStatus status,
        @Param("id") Long id,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    /**
     * Stage 结束：expectedStatus → targetStatus（终态），同时写下结束时间 now。条件更新，只有一次能成功。
     *
     * @return 更新到的行数；Stage 已经不是 expectedStatus，或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update StageBuild s
            set s.stageStatus = :targetStatus,
                s.finishedAt = :now
            where s.id = :stageBuildID
              and s.stageStatus = :expectedStatus
              and s.executionAttempt = :executionAttempt
            """)
    Integer transitionStageBuildStatus(
        @Param("stageBuildID") Long stageBuildID,
        @Param("expectedStatus") BuildStatus expectedStatus,
        @Param("targetStatus") BuildStatus targetStatus,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    @Query(
        """
            select s from StageBuild as s
            where s.stageID = ?1 and s.pipelineBuildID = ?2
            """)
    Optional<StageBuild> getStageBuildByStageConfigIDAndPipelineBuildID(
        Long stageConfigID, Long pipelineBuildID);
}
