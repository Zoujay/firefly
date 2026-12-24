package firefly.query.service;

import firefly.artifact.dao.ArtifactTriggerConfigDao;
import firefly.artifact.model.ArtifactTriggerConfigEntity;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.constant.TriggerOrigin;
import firefly.dao.jobconfig.IJobConfigDao;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.dao.stageconfig.IStageConfigDao;
import firefly.model.job.JobModel;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.pipeline.PipelineModel;
import firefly.model.stage.StageModel;
import firefly.query.dto.ArtifactOriginInfo;
import firefly.query.dto.BuildSummary;
import firefly.query.dto.DeployLock;
import firefly.query.dto.PageResponse;
import firefly.query.dto.PipelineDetail;
import firefly.query.dto.PipelineSummary;
import firefly.query.exception.PipelineQueryException;
import firefly.service.pipelineconfig.IPipelineConfigService;
import firefly.volcano.dao.VolcanoDeployBuildDao;
import firefly.volcano.dao.VolcanoDeployConfigDao;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 流水线的只读查询：列表、详情和部署锁。
 *
 * <p>只读本服务的数据库，不调用制品库服务和火山接口。每个方法是一个只读事务，看到的是同一个快照；各张表
 * 分别按 ID 批量读，在这里拼起来，不用 JOIN。
 */
@Service
public class PipelineQueryService {

    /** 已经发出、或者正在发出部署命令的部署记录所处的 phase。 */
    private static final List<DeployPhase> LIVE_PHASES =
        List.of(DeployPhase.DISPATCHING, DeployPhase.INVOKED);

    private final IPipelineConfigDao pipelineConfigDao;
    private final IStageConfigDao stageConfigDao;
    private final IJobConfigDao jobConfigDao;
    private final IPipelineBuildDao pipelineBuildDao;
    private final ArtifactTriggerConfigDao artifactTriggerConfigDao;
    private final VolcanoDeployConfigDao deployConfigDao;
    private final VolcanoDeployBuildDao deployBuildDao;
    private final IPipelineConfigService pipelineConfigService;
    private final BuildSummaryAssembler buildSummaryAssembler;

    public PipelineQueryService(
        IPipelineConfigDao pipelineConfigDao,
        IStageConfigDao stageConfigDao,
        IJobConfigDao jobConfigDao,
        IPipelineBuildDao pipelineBuildDao,
        ArtifactTriggerConfigDao artifactTriggerConfigDao,
        VolcanoDeployConfigDao deployConfigDao,
        VolcanoDeployBuildDao deployBuildDao,
        IPipelineConfigService pipelineConfigService,
        BuildSummaryAssembler buildSummaryAssembler) {
        this.pipelineConfigDao = pipelineConfigDao;
        this.stageConfigDao = stageConfigDao;
        this.jobConfigDao = jobConfigDao;
        this.pipelineBuildDao = pipelineBuildDao;
        this.artifactTriggerConfigDao = artifactTriggerConfigDao;
        this.deployConfigDao = deployConfigDao;
        this.deployBuildDao = deployBuildDao;
        this.pipelineConfigService = pipelineConfigService;
        this.buildSummaryAssembler = buildSummaryAssembler;
    }

    /** 一页流水线，新建的在前（按 ID 倒序），每条带着它最近的一次执行。 */
    @Transactional(readOnly = true)
    public PageResponse<PipelineSummary> list(int page, int size) {
        if ((long) (page - 1) * size > Integer.MAX_VALUE) {
            // JPA 的偏移量是 int，放不下这么靠后的页；这样的页里也不可能有流水线。
            return new PageResponse<>(List.of(), page, size, pipelineConfigDao.count());
        }
        Page<PipelineModel> pipelines =
            pipelineConfigDao.findAll(
                PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "id")));
        List<PipelineModel> models = pipelines.getContent();
        List<Long> pipelineIds = models.stream().map(PipelineModel::getId).toList();
        Map<Long, ArtifactOriginInfo> originInfos = artifactOriginInfos(models);
        Map<Long, JobCounts> counts = jobCounts(pipelineIds);
        Map<Long, BuildSummary> latestBuilds = latestBuilds(pipelineIds);

        List<PipelineSummary> items =
            models.stream()
                .map(
                    pipeline -> {
                        JobCounts count = counts.getOrDefault(pipeline.getId(), JobCounts.NONE);
                        return PipelineSummary.from(
                            pipeline,
                            originInfos.get(pipeline.getId()),
                            count.stages(),
                            count.jobs(),
                            count.deployJobs(),
                            latestBuilds.get(pipeline.getId()));
                    })
                .toList();
        return new PageResponse<>(items, page, size, pipelines.getTotalElements());
    }

    /** 一条流水线和它全部的 Stage、Job 配置；不存在时返回 404。 */
    @Transactional(readOnly = true)
    public PipelineDetail get(Long pipelineId) {
        PipelineModel pipeline =
            pipelineConfigDao
                .findById(pipelineId)
                .orElseThrow(() -> PipelineQueryException.pipelineNotFound(pipelineId));
        JobCounts count =
            jobCounts(List.of(pipelineId)).getOrDefault(pipelineId, JobCounts.NONE);
        return PipelineDetail.from(
            pipeline,
            artifactOriginInfos(List.of(pipeline)).get(pipelineId),
            count.stages(),
            count.jobs(),
            count.deployJobs(),
            pipelineConfigService.getStageConfigResponses(pipelineId));
    }

    /**
     * 这条流水线的部署 Job 现在被谁占着：同一个实例上的同一个应用，有部署记录处在 DISPATCHING 或者
     * INVOKED，并且它所属的执行正在运行（任何一条流水线，也包括这一条）。
     *
     * <p>先找正在运行的执行，再按执行 ID 找它们的部署记录（idx_volcano_deploy_build_pipeline）。同时运行的
     * 执行不会很多，所以 phase 上不需要索引。
     *
     * @return 每个（自己的部署 Job，占着它的部署记录）一项，占着它的执行新的在前，同一次执行里按自己的
     *     Job ID 从小到大；没有部署 Job 或者没有被占着时是空列表
     */
    @Transactional(readOnly = true)
    public List<DeployLock> deployLocks(Long pipelineId) {
        if (!pipelineConfigDao.existsById(pipelineId)) {
            throw PipelineQueryException.pipelineNotFound(pipelineId);
        }

        // 这条流水线自己的部署 Job，以及它们部署到的实例和应用。
        List<Long> stageIds =
            stageConfigDao.findAllByPipelines(List.of(pipelineId)).stream()
                .map(StageModel::getId)
                .toList();
        if (stageIds.isEmpty()) {
            return List.of();
        }
        Map<Long, JobModel> deployJobs =
            jobConfigDao.findAllByStages(stageIds).stream()
                .filter(job -> PluginType.VOLCANO_DEPLOY.name().equals(job.getPluginType()))
                .collect(Collectors.toMap(JobModel::getId, Function.identity()));
        if (deployJobs.isEmpty()) {
            return List.of();
        }
        List<VolcanoDeployConfigEntity> ownConfigs =
            deployConfigDao.findByJobConfigIdIn(deployJobs.keySet());
        if (ownConfigs.isEmpty()) {
            return List.of();
        }

        // 正在运行的执行里，已经发出或者正在发出命令的部署。
        Map<Long, PipelineBuild> runningBuilds =
            pipelineBuildDao.findByPipelineStatus(BuildStatus.RUNNING).stream()
                .collect(Collectors.toMap(PipelineBuild::getId, Function.identity()));
        if (runningBuilds.isEmpty()) {
            return List.of();
        }
        List<VolcanoDeployBuildEntity> liveRecords =
            deployBuildDao.findByPipelineBuildIdInAndPhaseIn(runningBuilds.keySet(), LIVE_PHASES);
        if (liveRecords.isEmpty()) {
            return List.of();
        }

        // 只留下部署到同一个实例、同一个应用的那些。
        Map<Long, VolcanoDeployConfigEntity> liveConfigs =
            deployConfigDao
                .findAllById(
                    liveRecords.stream()
                        .map(VolcanoDeployBuildEntity::getPluginId)
                        .distinct()
                        .toList())
                .stream()
                .collect(Collectors.toMap(VolcanoDeployConfigEntity::getId, Function.identity()));
        Set<Target> ownTargets =
            ownConfigs.stream().map(Target::of).collect(Collectors.toSet());
        List<VolcanoDeployBuildEntity> holders =
            liveRecords.stream()
                .filter(
                    record -> {
                        VolcanoDeployConfigEntity config = liveConfigs.get(record.getPluginId());
                        return config != null && ownTargets.contains(Target.of(config));
                    })
                .toList();
        if (holders.isEmpty()) {
            return List.of();
        }
        Map<Long, String> holderJobNames =
            jobConfigDao
                .findAllById(
                    holders.stream()
                        .map(record -> liveConfigs.get(record.getPluginId()).getJobConfigId())
                        .distinct()
                        .toList())
                .stream()
                .collect(Collectors.toMap(JobModel::getId, JobModel::getJobName));

        List<DeployLock> locks = new ArrayList<>();
        for (VolcanoDeployConfigEntity own : ownConfigs) {
            Target target = Target.of(own);
            for (VolcanoDeployBuildEntity holder : holders) {
                VolcanoDeployConfigEntity holderConfig = liveConfigs.get(holder.getPluginId());
                if (target.equals(Target.of(holderConfig))) {
                    locks.add(
                        DeployLock.from(
                            deployJobs.get(own.getJobConfigId()),
                            own,
                            holder,
                            runningBuilds.get(holder.getPipelineBuildId()),
                            holderJobNames.getOrDefault(holderConfig.getJobConfigId(), "")));
                }
            }
        }
        locks.sort(
            Comparator.comparing(DeployLock::pipelineBuildId, Comparator.reverseOrder())
                .thenComparing(DeployLock::jobId)
                .thenComparing(DeployLock::holderJobBuildId));
        return locks;
    }

    /** ARTIFACT 流水线的制品库和上传名；别的触发源不在结果里。 */
    private Map<Long, ArtifactOriginInfo> artifactOriginInfos(List<PipelineModel> pipelines) {
        List<Long> artifactPipelineIds =
            pipelines.stream()
                .filter(pipeline -> pipeline.getTriggerOrigin() == TriggerOrigin.ARTIFACT)
                .map(PipelineModel::getId)
                .toList();
        if (artifactPipelineIds.isEmpty()) {
            return Map.of();
        }
        return artifactTriggerConfigDao.findByPipelineIdIn(artifactPipelineIds).stream()
            .collect(
                Collectors.toMap(
                    ArtifactTriggerConfigEntity::getPipelineId, ArtifactOriginInfo::from));
    }

    /**
     * 每条流水线的 Stage 数、Job 数和部署 Job 数。Job 只读 stage_id 和 plugin_type 两列，不读带着部署脚本的
     * plugin_raw。
     */
    private Map<Long, JobCounts> jobCounts(List<Long> pipelineIds) {
        if (pipelineIds.isEmpty()) {
            return Map.of();
        }
        List<StageModel> stages = stageConfigDao.findAllByPipelines(pipelineIds);
        if (stages.isEmpty()) {
            return Map.of();
        }
        Map<Long, JobCounts> counts = new HashMap<>();
        Map<Long, Long> pipelineOfStage = new HashMap<>();
        for (StageModel stage : stages) {
            pipelineOfStage.put(stage.getId(), stage.getPipeline_id());
            counts.merge(stage.getPipeline_id(), new JobCounts(1, 0, 0), JobCounts::plus);
        }
        List<Object[]> jobs =
            jobConfigDao.findStageIdAndPluginTypeByStages(pipelineOfStage.keySet());
        for (Object[] job : jobs) {
            int deployJobs = PluginType.VOLCANO_DEPLOY.name().equals(job[1]) ? 1 : 0;
            counts.merge(
                pipelineOfStage.get((Long) job[0]),
                new JobCounts(0, 1, deployJobs),
                JobCounts::plus);
        }
        return counts;
    }

    /** 每条流水线 ID 最大的那一次执行；还没有执行过的流水线不在结果里。 */
    private Map<Long, BuildSummary> latestBuilds(List<Long> pipelineIds) {
        if (pipelineIds.isEmpty()) {
            return Map.of();
        }
        List<Long> buildIds = pipelineBuildDao.findLatestBuildIds(pipelineIds);
        if (buildIds.isEmpty()) {
            return Map.of();
        }
        return buildSummaryAssembler.assemble(pipelineBuildDao.findAllById(buildIds)).stream()
            .collect(Collectors.toMap(BuildSummary::pipelineId, Function.identity()));
    }

    /** 一条流水线里 Stage、Job 和部署 Job 的数量。 */
    private record JobCounts(int stages, int jobs, int deployJobs) {

        static final JobCounts NONE = new JobCounts(0, 0, 0);

        JobCounts plus(JobCounts other) {
            return new JobCounts(
                stages + other.stages, jobs + other.jobs, deployJobs + other.deployJobs);
        }
    }

    /** 一次部署的目标：哪台实例上的哪个应用。 */
    private record Target(String instanceId, String appName) {

        static Target of(VolcanoDeployConfigEntity config) {
            return new Target(config.getInstanceId(), config.getAppName());
        }
    }
}
