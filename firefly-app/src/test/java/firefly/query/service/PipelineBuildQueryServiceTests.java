package firefly.query.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.constant.BuildStatus;
import firefly.model.job.JobRelation;
import firefly.model.pipeline.PipelineBuild;
import firefly.query.dto.BuildSummary;
import firefly.query.dto.PipelineBuildPage;
import firefly.query.service.PipelineBuildSearch.BuildFilter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;

import java.util.EnumMap;
import java.util.List;
import java.util.Set;

/**
 * 执行查询里不经过数据库也能检查的规则：按制品筛选时只看用过这个制品的最近 1000 次执行；执行详情里的 Job 链
 * 按链头 Job 的 ID 从小到大排列。
 */
@ExtendWith(MockitoExtension.class)
class PipelineBuildQueryServiceTests {

    private static final String REPOSITORY_ID = "d470c1f6-2b1e-4c3a-9a55-0e1f2a3b4c5d";
    private static final String ARTIFACT_NAME = "order-service-1.9.0-SNAPSHOT.jar";

    @Mock
    private ArtifactTriggerDao artifactTriggerDao;

    @Mock
    private PipelineBuildSearch buildSearch;

    @Mock
    private BuildSummaryAssembler buildSummaryAssembler;

    @InjectMocks
    private PipelineBuildQueryService queryService;

    /**
     * 按制品筛选：先取用过这个制品的最近 1000 次执行，列表和状态计数都只在这些执行里查。状态计数去掉了状态
     * 条件，total 是所选状态的计数。
     */
    @Test
    void theArtifactFilterLooksOnlyAtTheNewestThousandBuildsThatUsedTheArtifact() {
        Set<Long> used = Set.of(907L, 905L, 903L);
        when(artifactTriggerDao.findPipelineBuildIdsByArtifact(
                REPOSITORY_ID, ARTIFACT_NAME, Limit.of(1000)))
            .thenReturn(List.of(907L, 905L, 903L));
        when(buildSearch.countByStatus(new BuildFilter(null, null, used)))
            .thenReturn(counts(1, 0, 2, 0));
        List<PipelineBuild> builds =
            List.of(new PipelineBuild().setId(905L), new PipelineBuild().setId(903L));
        when(buildSearch.page(new BuildFilter(null, Set.of(BuildStatus.SUCCESS), used), 1, 20))
            .thenReturn(builds);
        List<BuildSummary> summaries =
            builds.stream().map(build -> BuildSummary.from(build, null, null, null)).toList();
        when(buildSummaryAssembler.assemble(builds)).thenReturn(summaries);

        PipelineBuildPage page =
            queryService.list(
                null, List.of(BuildStatus.SUCCESS), REPOSITORY_ID, ARTIFACT_NAME, 1, 20);

        assertEquals(new PipelineBuildPage(summaries, 1, 20, 2, counts(1, 0, 2, 0)), page);
    }

    /**
     * 链头按 Job ID 从小到大排列，与关系行查出来的顺序无关（查询没有 ORDER BY）；链内顺着 next_job_id 走，
     * 链尾的 next_job_id 是 0。
     */
    @Test
    void chainsAreOrderedByTheIdOfTheirHeadJob() {
        List<JobRelation> relations =
            List.of(
                relation(30L, 31L, true),
                relation(12L, 0L, false),
                relation(10L, 11L, true),
                relation(31L, 0L, false),
                relation(20L, 0L, true),
                relation(11L, 12L, false));

        assertEquals(
            List.of(List.of(10L, 11L, 12L), List.of(20L), List.of(30L, 31L)),
            PipelineBuildQueryService.chains(relations));
    }

    /** 数据有环时（正常不会出现）在回到链上已有的 Job 之前停下。 */
    @Test
    void aChainStopsBeforeItRunsInACircle() {
        List<JobRelation> relations =
            List.of(relation(40L, 41L, true), relation(41L, 42L, false), relation(42L, 41L, false));

        assertEquals(List.of(List.of(40L, 41L, 42L)), PipelineBuildQueryService.chains(relations));
    }

    private static JobRelation relation(Long jobId, Long nextJobId, boolean head) {
        return new JobRelation()
            .setPipelineID(1L)
            .setStageID(7L)
            .setJobID(jobId)
            .setNextJobID(nextJobId)
            .setHeadJob(head);
    }

    private static EnumMap<BuildStatus, Long> counts(
        long running, long pending, long success, long failure) {
        EnumMap<BuildStatus, Long> counts = new EnumMap<>(BuildStatus.class);
        counts.put(BuildStatus.RUNNING, running);
        counts.put(BuildStatus.PENDING, pending);
        counts.put(BuildStatus.SUCCESS, success);
        counts.put(BuildStatus.FAILURE, failure);
        return counts;
    }
}
