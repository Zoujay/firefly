package firefly.volcano.dao;

import firefly.constant.BuildStatus;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 部署记录的读写。save() 只用来插入新的一行；已有的行只能用下面的 UPDATE 语句修改，它们都只写
 * 自己的那几列，并且带着条件，返回值是更新到的行数。
 */
@Repository
public interface VolcanoDeployBuildDao extends JpaRepository<VolcanoDeployBuildEntity, Long> {

    /** 这个 Job 当前的部署记录，也就是最近一次尝试的那一条。 */
    Optional<VolcanoDeployBuildEntity> findFirstByJobBuildIdOrderByExecutionAttemptDesc(
        Long jobBuildId);

    /** 一次构建的全部部署记录，每个 Job 的第一条是当前的。 */
    List<VolcanoDeployBuildEntity> findByPipelineBuildIdOrderByJobBuildIdAscExecutionAttemptDesc(
        Long pipelineBuildId);

    /** 这些构建里处于这些 phase 的部署记录，不排序。走 idx_volcano_deploy_build_pipeline。 */
    List<VolcanoDeployBuildEntity> findByPipelineBuildIdInAndPhaseIn(
        Collection<Long> pipelineBuildIds, Collection<DeployPhase> phases);

    /** 框架状态：开始执行。对同一次尝试重复调用也会更新到行。 */
    @Modifying
    @Query(
        """
            update VolcanoDeployBuildEntity b
            set b.status = firefly.constant.BuildStatus.RUNNING
            where b.id = :id
              and b.executionAttempt = :executionAttempt
            """)
    int markRunning(@Param("id") Long id, @Param("executionAttempt") Integer executionAttempt);

    /** 框架状态：终态。只接受 Runner 已经写下的那个结论。 */
    @Modifying
    @Query(
        """
            update VolcanoDeployBuildEntity b
            set b.status = :status
            where b.id = :id
              and b.executionAttempt = :executionAttempt
              and b.phase = firefly.volcano.model.DeployPhase.FINISHED
              and b.result = :result
            """)
    int updateTerminalStatus(
        @Param("id") Long id,
        @Param("executionAttempt") Integer executionAttempt,
        @Param("status") BuildStatus status,
        @Param("result") String result);

    /** PENDING → DISPATCHING：认领。只有更新到行的那一次执行可以发送命令。 */
    @Modifying
    @Query(
        """
            update VolcanoDeployBuildEntity b
            set b.phase = firefly.volcano.model.DeployPhase.DISPATCHING,
                b.invocationName = :invocationName,
                b.releaseId = :releaseId,
                b.dispatchStartedAt = :now
            where b.id = :id
              and b.phase = firefly.volcano.model.DeployPhase.PENDING
            """)
    int claim(
        @Param("id") Long id,
        @Param("invocationName") String invocationName,
        @Param("releaseId") String releaseId,
        @Param("now") LocalDateTime now);

    /** DISPATCHING → INVOKED：拿到了 InvocationId。 */
    @Modifying
    @Query(
        """
            update VolcanoDeployBuildEntity b
            set b.phase = firefly.volcano.model.DeployPhase.INVOKED,
                b.invocationId = :invocationId,
                b.providerRequestId = :providerRequestId,
                b.invokedAt = :now
            where b.id = :id
              and b.phase = firefly.volcano.model.DeployPhase.DISPATCHING
            """)
    int markInvoked(
        @Param("id") Long id,
        @Param("invocationId") String invocationId,
        @Param("providerRequestId") String providerRequestId,
        @Param("now") LocalDateTime now);

    /** expectedPhase → FINISHED：写下结论。providerRequestId 为 null 时保留原来的值。 */
    @Modifying
    @Query(
        """
            update VolcanoDeployBuildEntity b
            set b.phase = firefly.volcano.model.DeployPhase.FINISHED,
                b.result = :result,
                b.exitCode = :exitCode,
                b.errorCode = :errorCode,
                b.errorMessage = :errorMessage,
                b.providerErrorCode = :providerErrorCode,
                b.providerErrorMessage = :providerErrorMessage,
                b.providerRequestId = coalesce(:providerRequestId, b.providerRequestId),
                b.commandOutput = :commandOutput,
                b.finishedAt = :now
            where b.id = :id
              and b.phase = :expectedPhase
            """)
    int finish(
        @Param("id") Long id,
        @Param("expectedPhase") DeployPhase expectedPhase,
        @Param("result") String result,
        @Param("exitCode") Integer exitCode,
        @Param("errorCode") String errorCode,
        @Param("errorMessage") String errorMessage,
        @Param("providerErrorCode") String providerErrorCode,
        @Param("providerErrorMessage") String providerErrorMessage,
        @Param("providerRequestId") String providerRequestId,
        @Param("commandOutput") String commandOutput,
        @Param("now") LocalDateTime now);

    /** 记录已经有了结论，但上面没有 InvocationId：补写，结论不变。 */
    @Modifying
    @Query(
        """
            update VolcanoDeployBuildEntity b
            set b.invocationId = :invocationId
            where b.id = :id
              and b.phase = firefly.volcano.model.DeployPhase.FINISHED
              and b.invocationId = ''
            """)
    int fillInvocationId(@Param("id") Long id, @Param("invocationId") String invocationId);
}
