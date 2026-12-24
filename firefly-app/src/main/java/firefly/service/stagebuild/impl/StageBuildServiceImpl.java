package firefly.service.stagebuild.impl;

import firefly.bean.dto.StageBuildDto;
import firefly.constant.BuildStatus;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.model.stage.StageBuild;
import firefly.service.stagebuild.IStageBuildService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class StageBuildServiceImpl implements IStageBuildService {

    @Autowired
    private IStageBuildDao stageBuildDao;

    @Autowired
    private Clock clock;

    @Override
    public Long saveStageBuild(StageBuildDto stageBuildDto) {
        StageBuild stageBuild = this.assembleStageBuild(stageBuildDto);
        stageBuildDao.save(stageBuild);
        if (stageBuild.getId() != null && stageBuild.getId() > 0) {
            return stageBuild.getId();
        }
        return -1L;
    }

    @Override
    public StageBuildDto getStageBuildByID(Long id) {
        Optional<StageBuild> stageBuild = stageBuildDao.findById(id);
        return stageBuild.map(this::assembleStageBuildDto).orElse(null);
    }

    /**
     * 在调用方的业务事务中，把同一个 Stage 的 Job 终态处理串行化。数据库锁会一直持有，
     * 直到 Job 状态、Stage 状态、Inbox 成功状态和下游 Outbox 行一起提交。
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StageBuildDto lockStageBuild(Long stageBuildID, Integer executionAttempt) {
        StageBuild stageBuild =
            stageBuildDao
                .findForUpdate(stageBuildID, executionAttempt)
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "Stage build does not exist or executionAttempt is"
                                + " stale: "
                                + stageBuildID));
        return assembleStageBuildDto(stageBuild);
    }

    @Override
    public StageBuildDto getFirstStageToRun(Long pipelineBuildID) {
        List<StageBuild> stageBuilds =
            stageBuildDao.getStageBuildByPipelineBuildID(pipelineBuildID);
        if (CollectionUtils.isEmpty(stageBuilds)) {
            return null;
        }
        StageBuildDto stageBuildDto = new StageBuildDto();
        stageBuildDto.setPipelineBuildID(pipelineBuildID);
        for (StageBuild stageBuild : stageBuilds) {
            if (stageBuild.getStageStatus().name().equals(BuildStatus.PENDING.name())) {
                stageBuildDto.setStageBuildID(stageBuild.getId());
                stageBuildDto.setPipelineBuildID(stageBuild.getPipelineBuildID());
                stageBuildDto.setExecutionAttempt(stageBuild.getExecutionAttempt());
                stageBuildDto.setStatus(stageBuild.getStageStatus());
                return stageBuildDto;
            }
        }
        return stageBuildDto;
    }

    @Override
    public List<StageBuildDto> getStageBuildsByPipelineBuildID(Long pipelineBuildID) {
        List<StageBuild> stageBuilds =
            stageBuildDao.getStageBuildByPipelineBuildID(pipelineBuildID);
        if (CollectionUtils.isEmpty(stageBuilds)) {
            return Collections.emptyList();
        }
        List<StageBuildDto> result = new ArrayList<>();
        stageBuilds.forEach(stageBuild -> result.add(this.assembleStageBuildDto(stageBuild)));
        return result;
    }

    /**
     * 处理 Stage 消息时写下 Stage 的状态和时间。
     *
     * <ul>
     *   <li>RUNNING：startedAt 是 Stage RUNNING 消息被处理的时间，只在还没有值时写入。
     *   <li>SUCCESS、FAILURE：Stage 已经由 {@link #transitionStageBuildStatus} 结束，这里再写一次终态；
     *       finishedAt 只在还没有值时写入，保留 Stage 真正结束的时间。
     * </ul>
     *
     * @throws IllegalArgumentException status 是 PENDING：Stage 只在建单和重试时是 PENDING，不会有这样的消息
     */
    @Override
    public Boolean updateStageBuildStatusByID(
        BuildStatus status, Long id, Integer executionAttempt) {
        int res;
        if (status == BuildStatus.RUNNING) {
            res = stageBuildDao.markStageBuildRunning(id, executionAttempt, now());
        } else if (isTerminal(status)) {
            res = stageBuildDao.markStageBuildFinished(status, id, executionAttempt, now());
        } else {
            throw new IllegalArgumentException(
                "Stage build status cannot be set to " + status + ": " + id);
        }
        return res >= 1;
    }

    /**
     * Stage 结束：expectedStatus → targetStatus，同时写下结束时间，也就是 Stage 真正结束的那一刻。通常是
     * 最后一个在运行的 Job 有了结果的时候；Stage RUNNING 消息发现没有 Job 要运行时，是处理这条消息的时候。
     *
     * @throws IllegalArgumentException targetStatus 不是 SUCCESS 或 FAILURE
     */
    @Override
    public Boolean transitionStageBuildStatus(
        Long stageBuildID,
        BuildStatus expectedStatus,
        BuildStatus targetStatus,
        Integer executionAttempt) {
        if (!isTerminal(targetStatus)) {
            throw new IllegalArgumentException(
                "Stage build transition target must be SUCCESS or FAILURE: " + targetStatus);
        }
        Integer affectedRows =
            stageBuildDao.transitionStageBuildStatus(
                stageBuildID, expectedStatus, targetStatus, executionAttempt, now());
        return affectedRows == 1;
    }

    @Override
    public StageBuildDto getStageBuildByStageConfigIDAndPipelineBuildID(
        Long stageConfigID, Long pipelineBuildID) {
        Optional<StageBuild> stageBuild =
            stageBuildDao.getStageBuildByStageConfigIDAndPipelineBuildID(
                stageConfigID, pipelineBuildID);
        return stageBuild.map(this::assembleStageBuildDto).orElse(null);
    }

    private StageBuild assembleStageBuild(StageBuildDto stageBuildDto) {
        StageBuild stageBuild = new StageBuild();
        stageBuild
            .setStageStatus(stageBuildDto.getStatus())
            .setPipelineBuildID(stageBuildDto.getPipelineBuildID())
            .setExecutionAttempt(stageBuildDto.getExecutionAttempt())
            .setStageID(stageBuildDto.getStageConfigID());
        return stageBuild;
    }

    private StageBuildDto assembleStageBuildDto(StageBuild stageBuild) {
        StageBuildDto stageBuildDto = new StageBuildDto();
        stageBuildDto
            .setStageBuildID(stageBuild.getId())
            .setStatus(stageBuild.getStageStatus())
            .setPipelineBuildID(stageBuild.getPipelineBuildID())
            .setExecutionAttempt(stageBuild.getExecutionAttempt())
            .setStageConfigID(stageBuild.getStageID());
        return stageBuildDto;
    }

    private static boolean isTerminal(BuildStatus status) {
        return status == BuildStatus.SUCCESS || status == BuildStatus.FAILURE;
    }

    /** 写入时间列用的当前时间：UTC，截到微秒，与 DATETIME(6) 的精度一致。 */
    private LocalDateTime now() {
        return LocalDateTime.ofInstant(
            clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
