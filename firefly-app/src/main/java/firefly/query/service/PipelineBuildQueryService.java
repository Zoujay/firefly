package firefly.query.service;

import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.support.ArtifactNames;
import firefly.constant.BuildStatus;
import firefly.dao.jobbuild.IJobBuildDao;
import firefly.dao.jobconfig.IJobConfigDao;
import firefly.dao.jobconfig.IJobRelationDao;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.dao.stagebuild.IStageBuildDao;
import firefly.dao.stageconfig.IStageConfigDao;
import firefly.model.job.JobBuild;
import firefly.model.job.JobModel;
import firefly.model.job.JobRelation;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.stage.StageBuild;
import firefly.model.stage.StageModel;
import firefly.query.dto.BuildSummary;
import firefly.query.dto.PipelineBuildDetail;
import firefly.query.dto.PipelineBuildDetail.Job;
import firefly.query.dto.PipelineBuildDetail.Stage;
import firefly.query.dto.PipelineBuildPage;
import firefly.query.dto.PipelineBuildStats;
import firefly.query.exception.PipelineQueryErrorCodes;
import firefly.query.exception.PipelineQueryException;
import firefly.query.service.PipelineBuildSearch.BuildFilter;
import firefly.volcano.service.VolcanoDeploymentQueryService;

import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 执行的只读查询：列表、详情和按天的统计。
 *
 * <p>只读本服务的数据库，不调用制品库服务和火山接口。每个方法是一个只读事务，看到的是同一个快照；各张表
 * 分别按 ID 批量读，在这里拼起来，不用 JOIN。
 */
@Service
public class PipelineBuildQueryService {

    /** 按制品筛选时最多看多少次执行：用过这个制品的最近这么多次（按执行 ID）。 */
    static final int ARTIFACT_BUILD_LIMIT = 1000;

    private final IPipelineBuildDao pipelineBuildDao;
    private final IStageBuildDao stageBuildDao;
    private final IJobBuildDao jobBuildDao;
    private final IStageConfigDao stageConfigDao;
    private final IJobConfigDao jobConfigDao;
    private final IJobRelationDao jobRelationDao;
    private final ArtifactTriggerDao artifactTriggerDao;
    private final PipelineBuildSearch buildSearch;
    private final BuildSummaryAssembler buildSummaryAssembler;
    private final VolcanoDeploymentQueryService deploymentQueryService;
    private final Clock clock;

    public PipelineBuildQueryService(
        IPipelineBuildDao pipelineBuildDao,
        IStageBuildDao stageBuildDao,
        IJobBuildDao jobBuildDao,
        IStageConfigDao stageConfigDao,
        IJobConfigDao jobConfigDao,
        IJobRelationDao jobRelationDao,
        ArtifactTriggerDao artifactTriggerDao,
        PipelineBuildSearch buildSearch,
        BuildSummaryAssembler buildSummaryAssembler,
        VolcanoDeploymentQueryService deploymentQueryService,
        Clock clock) {
        this.pipelineBuildDao = pipelineBuildDao;
        this.stageBuildDao = stageBuildDao;
        this.jobBuildDao = jobBuildDao;
        this.stageConfigDao = stageConfigDao;
        this.jobConfigDao = jobConfigDao;
        this.jobRelationDao = jobRelationDao;
        this.artifactTriggerDao = artifactTriggerDao;
        this.buildSearch = buildSearch;
        this.buildSummaryAssembler = buildSummaryAssembler;
        this.deploymentQueryService = deploymentQueryService;
        this.clock = clock;
    }

    /**
     * 一页执行，新的在前，带着各个状态的数量。筛选条件见 PipelineBuildQueryController#list。
     *
     * @param statuses 要看的状态；null、空列表和其中的 null 元素都不算筛选条件
     * @param repositoryId 和 artifactName 一起给，空白等于没有给
     */
    @Transactional(readOnly = true)
    public PipelineBuildPage list(
        Long pipelineId,
        List<BuildStatus> statuses,
        String repositoryId,
        String artifactName,
        int page,
        int size) {
        boolean byRepository = StringUtils.hasText(repositoryId);
        boolean byArtifact = StringUtils.hasText(artifactName);
        if (byRepository != byArtifact) {
            throw new PipelineQueryException(
                HttpStatus.BAD_REQUEST,
                PipelineQueryErrorCodes.PIPELINE_QUERY_INVALID,
                "repositoryId and artifactName must be given together");
        }
        Set<Long> buildIds = null;
        if (byRepository) {
            List<Long> ids = buildsOfArtifact(repositoryId, artifactName);
            if (ids.isEmpty()) {
                return new PipelineBuildPage(List.of(), page, size, 0, zeroCounts());
            }
            buildIds = new HashSet<>(ids);
        }
        Set<BuildStatus> wanted = EnumSet.noneOf(BuildStatus.class);
        if (statuses != null) {
            statuses.stream().filter(Objects::nonNull).forEach(wanted::add);
        }
        BuildFilter filter = new BuildFilter(pipelineId, wanted, buildIds);

        // 状态计数不看状态条件；total 由它得出，两者总是一致。
        EnumMap<BuildStatus, Long> counts = buildSearch.countByStatus(filter.withoutStatuses());
        long total =
            (wanted.isEmpty() ? counts.keySet() : wanted).stream().mapToLong(counts::get).sum();
        // 这一页的第一条已经超出总数（包括总数是 0）时不必再查；页码再大，偏移量也不会溢出。
        boolean pastTheEnd = (long) (page - 1) * size >= total;
        List<PipelineBuild> builds = pastTheEnd ? List.of() : buildSearch.page(filter, page, size);
        return new PipelineBuildPage(
            buildSummaryAssembler.assemble(builds), page, size, total, counts);
    }

    /** 一次执行的详情：概要、按 stageOrder 排列的 Stage 和它们的 Job 链、部署记录。不存在时返回 404。 */
    @Transactional(readOnly = true)
    public PipelineBuildDetail get(Long pipelineBuildId) {
        PipelineBuild build =
            pipelineBuildDao
                .findById(pipelineBuildId)
                .orElseThrow(() -> PipelineQueryException.pipelineBuildNotFound(pipelineBuildId));
        BuildSummary summary = buildSummaryAssembler.assemble(List.of(build)).getFirst();
        return PipelineBuildDetail.from(
            summary,
            stagesOf(pipelineBuildId),
            deploymentQueryService.findDeployments(pipelineBuildId));
    }

    /** 最近 days 天里每天触发的执行数，按当前状态计数；一天从 utcOffsetMinutes 所在时区的零点开始。 */
    @Transactional(readOnly = true)
    public PipelineBuildStats stats(int days, int utcOffsetMinutes) {
        StatsWindow window = window(clock.instant(), days, utcOffsetMinutes);
        List<Object[]> rows =
            pipelineBuildDao.countByLocalDayAndStatus(
                utcOffsetMinutes, window.fromUtc(), window.toUtc());
        return new PipelineBuildStats(utcOffsetMinutes, bucket(rows, window.today(), days));
    }

    /**
     * 统计的时间范围。
     *
     * @param today 在那个时区里今天的日期
     * @param fromUtc 第一天的零点，换成 UTC
     * @param toUtc 明天的零点，换成 UTC；范围不含它
     */
    record StatsWindow(LocalDate today, LocalDateTime fromUtc, LocalDateTime toUtc) {

    }

    /** 以 now 所在的那一天为最后一天，往前一共 days 天。 */
    static StatsWindow window(Instant now, int days, int utcOffsetMinutes) {
        ZoneOffset offset = ZoneOffset.ofTotalSeconds(utcOffsetMinutes * 60);
        LocalDate today = LocalDate.ofInstant(now, offset);
        return new StatsWindow(
            today,
            utcMidnightOf(today.minusDays(days - 1L), offset),
            utcMidnightOf(today.plusDays(1), offset));
    }

    /**
     * 把查询结果排成每天一项：一共 days 项，最早的在前，最后一项是 today。没有执行的那天、那个状态是 0；
     * 范围以外的行和认不出的状态不算。
     *
     * @param rows 每行是 [本地日期 yyyy-MM-dd, 状态, 数量]
     */
    static List<PipelineBuildStats.Day> bucket(List<Object[]> rows, LocalDate today, int days) {
        LocalDate first = today.minusDays(days - 1L);
        List<EnumMap<BuildStatus, Long>> counts = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            counts.add(new EnumMap<>(BuildStatus.class));
        }
        for (Object[] row : rows) {
            long index = ChronoUnit.DAYS.between(first, LocalDate.parse(String.valueOf(row[0])));
            BuildStatus status = statusOf(row[1]);
            if (index < 0 || index >= days || status == null) {
                continue;
            }
            counts.get((int) index).merge(status, ((Number) row[2]).longValue(), Long::sum);
        }
        List<PipelineBuildStats.Day> result = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            EnumMap<BuildStatus, Long> day = counts.get(i);
            result.add(
                new PipelineBuildStats.Day(
                    first.plusDays(i).toString(),
                    day.getOrDefault(BuildStatus.PENDING, 0L),
                    day.getOrDefault(BuildStatus.RUNNING, 0L),
                    day.getOrDefault(BuildStatus.SUCCESS, 0L),
                    day.getOrDefault(BuildStatus.FAILURE, 0L)));
        }
        return result;
    }

    /** 那个时区里某一天的零点，换成 UTC。 */
    private static LocalDateTime utcMidnightOf(LocalDate date, ZoneOffset offset) {
        return LocalDateTime.ofInstant(date.atStartOfDay().toInstant(offset), ZoneOffset.UTC);
    }

    private static BuildStatus statusOf(Object value) {
        for (BuildStatus status : BuildStatus.values()) {
            if (status.name().equals(value)) {
                return status;
            }
        }
        return null;
    }

    /**
     * 用过这个制品的最近 {@value #ARTIFACT_BUILD_LIMIT} 次执行。不可能是制品库 ID 或者制品名的值（格式和
     * 触发时的校验相同）不会有执行用过，不必查询。
     */
    private List<Long> buildsOfArtifact(String repositoryId, String artifactName) {
        if (!ArtifactNames.isRepositoryId(repositoryId)
            || !ArtifactNames.isArtifactName(artifactName)) {
            return List.of();
        }
        return artifactTriggerDao.findPipelineBuildIdsByArtifact(
            repositoryId, artifactName, Limit.of(ARTIFACT_BUILD_LIMIT));
    }

    private static EnumMap<BuildStatus, Long> zeroCounts() {
        EnumMap<BuildStatus, Long> counts = new EnumMap<>(BuildStatus.class);
        for (BuildStatus status : BuildStatus.values()) {
            counts.put(status, 0L);
        }
        return counts;
    }

    /** 一次执行的各个 Stage，按 stageOrder 排列，每个带着它的 Job 链。 */
    private List<Stage> stagesOf(Long pipelineBuildId) {
        List<StageBuild> stageBuilds = stageBuildDao.findAllByPipelineBuild(pipelineBuildId);
        if (stageBuilds.isEmpty()) {
            return List.of();
        }
        Map<Long, StageModel> stageConfigs =
            byId(
                stageConfigDao.findAllById(
                    stageBuilds.stream().map(StageBuild::getStageID).distinct().toList()),
                StageModel::getId);

        // 每个 Stage 构建里每个 Job 的构建。同一个 Job 有几行时取 ID 最大的那一行，与
        // IJobBuildDao.getJobBuildByJobConfigIDAndStageBuildID 相同。
        Map<Long, Map<Long, JobBuild>> jobBuilds = new HashMap<>();
        List<JobBuild> allJobBuilds =
            jobBuildDao.findAllByStageBuilds(stageBuilds.stream().map(StageBuild::getId).toList());
        for (JobBuild jobBuild : allJobBuilds) {
            jobBuilds
                .computeIfAbsent(jobBuild.getStageBuildID(), id -> new HashMap<>())
                .merge(
                    jobBuild.getJobID(),
                    jobBuild,
                    (one, other) -> one.getId() > other.getId() ? one : other);
        }
        List<Long> jobIds = allJobBuilds.stream().map(JobBuild::getJobID).distinct().toList();
        Map<Long, JobModel> jobConfigs =
            jobIds.isEmpty() ? Map.of() : byId(jobConfigDao.findAllById(jobIds), JobModel::getId);
        Map<Long, List<JobRelation>> relations =
            stageConfigs.isEmpty()
                ? Map.of()
                : jobRelationDao.findAllByStages(stageConfigs.keySet()).stream()
                    .collect(Collectors.groupingBy(JobRelation::getStageID));

        // 配置不在了的 Stage 和 Job 不会出现（流水线不能修改也不能删除）；万一有，就跳过它们。
        List<StageBuild> ordered =
            stageBuilds.stream()
                .filter(stageBuild -> stageConfigs.containsKey(stageBuild.getStageID()))
                .sorted(
                    Comparator.comparing(
                        stageBuild -> stageConfigs.get(stageBuild.getStageID()).getStageOrder()))
                .toList();
        List<Stage> stages = new ArrayList<>();
        for (StageBuild stageBuild : ordered) {
            StageModel config = stageConfigs.get(stageBuild.getStageID());
            Map<Long, JobBuild> jobsOfStage = jobBuilds.getOrDefault(stageBuild.getId(), Map.of());
            List<List<Job>> chains = new ArrayList<>();
            for (List<Long> chain : chains(relations.getOrDefault(config.getId(), List.of()))) {
                List<Job> jobs =
                    chain.stream()
                        .filter(jobsOfStage::containsKey)
                        .filter(jobConfigs::containsKey)
                        .map(jobId -> Job.from(jobsOfStage.get(jobId), jobConfigs.get(jobId)))
                        .toList();
                if (!jobs.isEmpty()) {
                    chains.add(jobs);
                }
            }
            stages.add(Stage.from(stageBuild, config, chains));
        }
        return stages;
    }

    /**
     * 一个 Stage 的 Job 链，每条是链上的 Job ID：链头按 Job ID 从小到大排列，与流水线详情相同，链内顺着
     * next_job_id 走。
     */
    static List<List<Long>> chains(List<JobRelation> relations) {
        Map<Long, JobRelation> byJob = new HashMap<>();
        for (JobRelation relation : relations) {
            byJob.put(relation.getJobID(), relation);
        }
        List<List<Long>> chains = new ArrayList<>();
        List<Long> heads =
            relations.stream()
                .filter(JobRelation::isHeadJob)
                .map(JobRelation::getJobID)
                .sorted()
                .toList();
        for (Long head : heads) {
            List<Long> chain = new ArrayList<>();
            JobRelation current = byJob.get(head);
            // 链尾的 next_job_id 是 0，没有这样的 Job；数据有环时在回到链上的 Job 之前停下。
            while (current != null && !chain.contains(current.getJobID())) {
                chain.add(current.getJobID());
                current = byJob.get(current.getNextJobID());
            }
            chains.add(chain);
        }
        return chains;
    }

    private static <T> Map<Long, T> byId(List<T> entities, Function<T, Long> id) {
        return entities.stream().collect(Collectors.toMap(id, Function.identity()));
    }
}
