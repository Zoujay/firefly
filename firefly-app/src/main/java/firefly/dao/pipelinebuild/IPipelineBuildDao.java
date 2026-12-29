package firefly.dao.pipelinebuild;

import firefly.constant.BuildStatus;
import firefly.model.pipeline.PipelineBuild;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface IPipelineBuildDao extends JpaRepository<PipelineBuild, Long> {

    /** 每条流水线 ID 最大的那一次执行的 ID；还没有执行过的流水线不在结果里。走 idx_pipeline_id。 */
    @Query(
        """
            select max(p.id) from PipelineBuild p
            where p.pipelineID in :pipelineIds
            group by p.pipelineID
            """)
    List<Long> findLatestBuildIds(@Param("pipelineIds") Collection<Long> pipelineIds);

    /** 处于某个状态的全部执行。部署锁查询用它读正在运行的执行：同时运行的执行不会很多。 */
    List<PipelineBuild> findByPipelineStatus(BuildStatus status);

    /**
     * 触发时间在 [fromUtc, toUtc) 里的执行，按本地日期和当前状态计数。本地日期是 created_at 加上
     * offsetMinutes 分钟之后的日期，形如 2026-12-23。
     *
     * <p>GROUP BY 用的是 SELECT 里的别名：表达式里有参数，开着 ONLY_FULL_GROUP_BY 时 MySQL 认不出两处
     * 是同一个表达式。范围条件和状态都在 idx_pipeline_build_created 里，不用回表。
     *
     * @return 每行是 [本地日期, 状态, 数量]，最多是天数乘以 4 行
     */
    @Query(
        value =
            """
                select cast(date(date_add(b.created_at, interval :offsetMinutes minute)) as char)
                           as local_day,
                       b.pipeline_status as build_status,
                       count(*) as builds
                from pipeline_build b
                where b.created_at >= :fromUtc
                  and b.created_at < :toUtc
                group by local_day, build_status
                """,
        nativeQuery = true)
    List<Object[]> countByLocalDayAndStatus(
        @Param("offsetMinutes") int offsetMinutes,
        @Param("fromUtc") LocalDateTime fromUtc,
        @Param("toUtc") LocalDateTime toUtc);

    /**
     * 构建开始运行：改成 RUNNING。startedAt 只在还没有值时写入，同一条消息再处理一次时保留第一次的
     * 时间；重试的构建在认领时（{@link #claimRetry}）已经写过。
     *
     * @return 更新到的行数；构建不存在或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update PipelineBuild p
            set p.pipelineStatus = firefly.constant.BuildStatus.RUNNING,
                p.startedAt = coalesce(p.startedAt, :now)
            where p.id = :pipelineBuildID
              and p.executionAttempt = :executionAttempt
            """)
    int markPipelineBuildRunning(
        @Param("pipelineBuildID") Long pipelineBuildID,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    /**
     * 构建结束：改成终态 status。finishedAt 只在还没有值时写入，同一条消息再处理一次时保留第一次的时间。
     *
     * @return 更新到的行数；构建不存在或者 executionAttempt 已经过期时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update PipelineBuild p
            set p.pipelineStatus = :status,
                p.finishedAt = coalesce(p.finishedAt, :now)
            where p.id = :pipelineBuildID
              and p.executionAttempt = :executionAttempt
            """)
    int markPipelineBuildFinished(
        @Param("pipelineBuildID") Long pipelineBuildID,
        @Param("status") BuildStatus status,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("now") LocalDateTime now);

    /**
     * 认领一次重试：expectedStatus → targetStatus，尝试次数加一。新的一轮从这一刻开始：startedAt 写成
     * now，上一轮的 finishedAt 清掉。
     *
     * @return 更新到的行数；构建不存在或者不是 expectedStatus 时为 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
            update PipelineBuild p
            set p.pipelineStatus = :targetStatus,
                p.executionAttempt = p.executionAttempt + 1,
                p.startedAt = :now,
                p.finishedAt = null
            where p.id = :pipelineBuildID
              and p.pipelineStatus = :expectedStatus
            """)
    int claimRetry(
        @Param("pipelineBuildID") Long pipelineBuildID,
        @Param("expectedStatus") BuildStatus expectedStatus,
        @Param("targetStatus") BuildStatus targetStatus,
        @Param("now") LocalDateTime now);
}
