package firefly.service.jobbuild.impl;

import firefly.bean.dto.JobBuildDto;
import firefly.bean.dto.JobRelationDto;
import firefly.constant.BuildStatus;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.model.job.JobBuild;
import firefly.service.jobbuild.IJobBuildService;
import firefly.service.jobconfig.IJobRelationService;
import firefly.service.stagebuild.IStageBuildService;
import firefly.service.stageconfig.IStageConfigService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Service
@Transactional
public class JobBuildServiceImpl implements IJobBuildService {

    @Autowired
    private IJobBuildDao jobBuildDao;

    @Autowired
    private IStageBuildService stageBuildService;

    @Autowired
    private IJobRelationService jobRelationService;

    @Autowired
    private IStageConfigService stageConfig;

    @Autowired
    private Clock clock;

    @Override
    public Long saveJobBuild(JobBuildDto jobBuildDto) {
        JobBuild jobBuild = this.assembleJobBuild(jobBuildDto, BuildStatus.PENDING);
        jobBuildDao.save(jobBuild);
        if (jobBuild.getId() != null && jobBuild.getId() > 0) {
            return jobBuild.getId();
        }
        return -1L;
    }

    @Override
    public JobBuildDto getJobBuildByID(Long jobBuildID) {
        Optional<JobBuild> jobBuild = jobBuildDao.findById(jobBuildID);
        return jobBuild.map(this::assembleJobBuildDto).orElse(null);
    }

    /**
     * 写下 Job 的状态和时间。
     *
     * <ul>
     *   <li>RUNNING：PENDING → RUNNING，startedAt 是 Job RUNNING 消息被处理的时间。处理被中断的 Job
     *       已经是 RUNNING，重新运行时返回 false，开始时间保留第一次的。
     *   <li>SUCCESS、FAILURE：RUNNING → 终态，finishedAt 是 Job 终态消息被处理的时间，比 Plugin 真正
     *       结束晚两次 Kafka 投递（Plugin 消息和 Job 消息）。
     * </ul>
     *
     * @throws IllegalArgumentException status 是 PENDING：Job 只在建单和重试时是 PENDING，不会有这样的消息
     */
    @Override
    public Boolean updateJobBuildStatus(
        Long jobBuildID, BuildStatus status, Integer executionAttempt) {
        int result;
        if (status == BuildStatus.RUNNING) {
            result = jobBuildDao.startJobBuild(jobBuildID, executionAttempt, now());
        } else if (status == BuildStatus.SUCCESS || status == BuildStatus.FAILURE) {
            result = jobBuildDao.finishJobBuild(jobBuildID, status, executionAttempt, now());
        } else {
            throw new IllegalArgumentException(
                "Job build status cannot be set to " + status + ": " + jobBuildID);
        }
        return result == 1;
    }

    @Override
    public JobBuildDto getJobBuildByJobConfigIDAndStageBuildID(
        Long jobConfigID, Long stageBuildID) {
        Optional<JobBuild> jobBuildOptional =
            jobBuildDao.getJobBuildByJobConfigIDAndStageBuildID(jobConfigID, stageBuildID);
        return jobBuildOptional.map(this::assembleJobBuildDto).orElse(null);
    }

    @Override
    public List<JobBuildDto> getHeadJobBuildsByStageBuildID(Long stageConfigID, Long stageBuildID) {
        List<JobBuildDto> jobBuildDtos = new ArrayList<>();
        List<JobRelationDto> jobRelationDtos =
            jobRelationService.getAllHeadJobRelationByStageID(stageConfigID);
        List<JobBuild> jobBuilds = jobBuildDao.getJobBuildsByStageBuildID(stageBuildID);
        for (JobBuild build : jobBuilds) {
            for (JobRelationDto jobRelationDto : jobRelationDtos) {
                if (Objects.equals(jobRelationDto.getJobID(), build.getJobID())) {
                    JobBuildDto jobBuildDto = this.assembleJobBuildDto(build);
                    jobBuildDtos.add(jobBuildDto);
                }
            }
        }
        return jobBuildDtos;
    }

    @Override
    public List<JobBuildDto> getRunnableJobBuildsByStageBuildID(
        Long stageConfigID, Long stageBuildID) {
        List<JobBuild> jobBuilds = jobBuildDao.getJobBuildsByStageBuildID(stageBuildID);
        Map<Long, JobBuild> jobBuildByConfigID = new HashMap<>();
        for (JobBuild jobBuild : jobBuilds) {
            jobBuildByConfigID.put(jobBuild.getJobID(), jobBuild);
        }

        List<JobBuildDto> runnableJobs = new ArrayList<>();
        List<JobRelationDto> headRelations =
            jobRelationService.getAllHeadJobRelationByStageID(stageConfigID);
        for (JobRelationDto headRelation : headRelations) {
            List<JobRelationDto> chain =
                jobRelationService.getJobRelationByStageIDAndHeadJobID(
                    stageConfigID, headRelation.getJobID());
            for (JobRelationDto relation : chain) {
                JobBuild jobBuild = jobBuildByConfigID.get(relation.getJobID());
                if (jobBuild != null && jobBuild.getJobStatus() != BuildStatus.SUCCESS) {
                    runnableJobs.add(assembleJobBuildDto(jobBuild));
                    break;
                }
            }
        }
        return runnableJobs;
    }

    @Override
    public List<JobBuildDto> getTailJobBuildsByStageBuildID(Long stageConfigID, Long stageBuildID) {
        return getTailJobBuilds(
            stageConfigID, jobBuildDao.getJobBuildsByStageBuildID(stageBuildID));
    }

    /**
     * 在 Stage 行已被加锁之后执行加锁读。加锁读会绕过过期的 REPEATABLE READ 快照，
     * 因此调用方能看到同一个 Stage 下此前所有已提交的 Job 状态。
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<JobBuildDto> getJobBuildsForUpdate(Long stageBuildID) {
        List<JobBuildDto> jobBuildDtos = new ArrayList<>();
        for (JobBuild jobBuild : jobBuildDao.getJobBuildsByStageBuildIDForUpdate(stageBuildID)) {
            jobBuildDtos.add(assembleJobBuildDto(jobBuild));
        }
        return jobBuildDtos;
    }

    private List<JobBuildDto> getTailJobBuilds(Long stageConfigID, List<JobBuild> jobBuilds) {
        List<JobBuildDto> jobBuildDtos = new ArrayList<>();
        List<JobRelationDto> jobRelationDtos =
            jobRelationService.getAllTailJobRelationByStageID(stageConfigID);
        for (JobBuild build : jobBuilds) {
            for (JobRelationDto jobRelationDto : jobRelationDtos) {
                if (Objects.equals(jobRelationDto.getJobID(), build.getJobID())) {
                    JobBuildDto jobBuildDto = this.assembleJobBuildDto(build);
                    jobBuildDtos.add(jobBuildDto);
                }
            }
        }
        return jobBuildDtos;
    }

    @Override
    public BuildStatus calculateStageStatus(List<JobBuildDto> jobBuildDtos) {
        int running = 0;
        int pending = 0;
        int failure = 0;
        int success = 0;
        for (JobBuildDto jobBuildDto : jobBuildDtos) {
            switch (jobBuildDto.getStatus()) {
                case SUCCESS -> success++;
                case FAILURE -> failure++;
                case PENDING -> pending++;
                case RUNNING -> running++;
            }
        }
        int len = jobBuildDtos.size();
        if (failure >= 1) {
            return BuildStatus.FAILURE;
        }
        if (len == success) {
            return BuildStatus.SUCCESS;
        }
        if (len == pending) {
            return BuildStatus.PENDING;
        }
        return BuildStatus.RUNNING;
    }

    /**
     * Stage 只有在没有 Job 运行时才会结束，因此 Stage 一旦失败，它下面就不会再有 Job 在执行：
     *
     * <ul>
     *   <li>还有 Job 在运行：没有结束，等它们有了结果再判断。
     *   <li>没有 Job 在运行，并且有 Job 失败：FAILURE。失败之后不会再启动新的 Job，所以其余
     *       Job Chain 中还没开始的 Job 会停在 PENDING，重试时再运行。
     *   <li>没有失败，并且每条 Job Chain 的尾 Job 都成功：SUCCESS。
     *   <li>其余情况：没有结束，还有 Job 等待启动。
     * </ul>
     */
    @Override
    public Optional<BuildStatus> calculateFinishedStageStatus(
        Long stageConfigID, List<JobBuildDto> jobBuildDtos) {
        boolean failed = false;
        for (JobBuildDto jobBuildDto : jobBuildDtos) {
            if (jobBuildDto.getStatus() == BuildStatus.RUNNING) {
                return Optional.empty();
            }
            if (jobBuildDto.getStatus() == BuildStatus.FAILURE) {
                failed = true;
            }
        }
        if (failed) {
            return Optional.of(BuildStatus.FAILURE);
        }

        Set<Long> tailJobConfigIDs = new HashSet<>();
        for (JobRelationDto tailRelation :
            jobRelationService.getAllTailJobRelationByStageID(stageConfigID)) {
            tailJobConfigIDs.add(tailRelation.getJobID());
        }
        for (JobBuildDto jobBuildDto : jobBuildDtos) {
            if (tailJobConfigIDs.contains(jobBuildDto.getJobConfigID())
                && jobBuildDto.getStatus() != BuildStatus.SUCCESS) {
                return Optional.empty();
            }
        }
        return Optional.of(BuildStatus.SUCCESS);
    }

    private JobBuild assembleJobBuild(JobBuildDto jobBuildDto, BuildStatus status) {
        JobBuild jobBuild = new JobBuild();
        jobBuild.setStageBuildID(jobBuildDto.getStageBuildID())
            .setJobID(jobBuildDto.getJobConfigID())
            .setExecutionAttempt(jobBuildDto.getExecutionAttempt())
            .setJobStatus(status);
        return jobBuild;
    }

    private JobBuildDto assembleJobBuildDto(JobBuild jobBuild) {
        JobBuildDto dto = new JobBuildDto();
        dto.setStageBuildID(jobBuild.getStageBuildID())
            .setJobConfigID(jobBuild.getJobID())
            .setJobBuildID(jobBuild.getId())
            .setExecutionAttempt(jobBuild.getExecutionAttempt())
            .setStatus(jobBuild.getJobStatus());
        return dto;
    }

    /** 写入时间列用的当前时间：UTC，截到微秒，与 DATETIME(6) 的精度一致。 */
    private LocalDateTime now() {
        return LocalDateTime.ofInstant(
            clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
