package firefly.service.jobbuild;

import firefly.bean.dto.JobBuildDto;
import firefly.constant.BuildStatus;

import java.util.List;
import java.util.Optional;

public interface IJobBuildService {

    Long saveJobBuild(JobBuildDto jobBuild);

    JobBuildDto getJobBuildByID(Long jobBuildID);

    Boolean updateJobBuildStatus(Long jobBuildID, BuildStatus status, Integer executionAttempt);

    JobBuildDto getJobBuildByJobConfigIDAndStageBuildID(Long jobConfigID, Long stageBuildID);

    List<JobBuildDto> getHeadJobBuildsByStageBuildID(Long stageConfigID, Long stageBuildID);

    List<JobBuildDto> getRunnableJobBuildsByStageBuildID(Long stageConfigID, Long stageBuildID);

    List<JobBuildDto> getTailJobBuildsByStageBuildID(Long stageConfigID, Long stageBuildID);

    /** 加锁读取一个 Stage 的全部 Job 构建；调用前必须已经锁住 Stage 行。 */
    List<JobBuildDto> getJobBuildsForUpdate(Long stageBuildID);

    BuildStatus calculateStageStatus(List<JobBuildDto> jobBuildDtos);

    /**
     * 根据一个 Stage 全部 Job 的状态判断它是否已经结束。
     *
     * @return Stage 已经结束时返回它的终态（SUCCESS 或 FAILURE）；还有 Job 在运行或等待启动时返回空。
     */
    Optional<BuildStatus> calculateFinishedStageStatus(
        Long stageConfigID, List<JobBuildDto> jobBuildDtos);
}
