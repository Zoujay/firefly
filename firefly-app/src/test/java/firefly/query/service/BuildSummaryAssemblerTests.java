package firefly.query.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.constant.BuildStatus;
import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.dao.triggermessage.IGithubTriggerDao;
import firefly.model.pipeline.PipelineBuild;
import firefly.model.pipeline.PipelineModel;
import firefly.model.trigger.GithubTriggerEntity;
import firefly.query.dto.BuildSummary;
import firefly.query.dto.BuildTriggerKind;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 执行概要的拼装：触发源决定去哪张表找触发信息，只有带 deliveryId 的 GitHub 触发记录才算 Webhook 触发，
 * 顺序与传入的相同，没有执行时什么都不读。
 */
@ExtendWith(MockitoExtension.class)
class BuildSummaryAssemblerTests {

    private static final String SHA256 =
        "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";

    @Mock
    private IPipelineConfigDao pipelineConfigDao;

    @Mock
    private ArtifactTriggerDao artifactTriggerDao;

    @Mock
    private IGithubTriggerDao githubTriggerDao;

    @InjectMocks
    private BuildSummaryAssembler assembler;

    /** ARTIFACT 的执行带着制品快照，是手动执行；库里的 UTC 时间变成 Instant。 */
    @Test
    void anArtifactBuildCarriesItsArtifactSnapshot() {
        PipelineBuild build =
            build(101L, 1L, BuildStatus.SUCCESS)
                .setExecutionAttempt(1)
                .setCreatedAt(LocalDateTime.parse("2026-12-23T03:00:00.000001"))
                .setStartedAt(LocalDateTime.parse("2026-12-23T03:20:00.000002"))
                .setFinishedAt(LocalDateTime.parse("2026-12-23T03:21:04.000003"));
        when(pipelineConfigDao.findAllById(List.of(1L)))
            .thenReturn(List.of(pipeline(1L, "order-service-release", TriggerOrigin.ARTIFACT)));
        when(artifactTriggerDao.findByPipelineBuildIdIn(List.of(101L)))
            .thenReturn(List.of(artifactTrigger(101L)));

        BuildSummary summary = assembler.assemble(List.of(build)).getFirst();

        assertEquals(
            new BuildSummary(
                101L,
                1L,
                "order-service-release",
                TriggerOrigin.ARTIFACT,
                BuildStatus.SUCCESS,
                1,
                BuildTriggerKind.MANUAL,
                Instant.parse("2026-12-23T03:00:00.000001Z"),
                Instant.parse("2026-12-23T03:20:00.000002Z"),
                Instant.parse("2026-12-23T03:21:04.000003Z"),
                new BuildSummary.Artifact(
                    "d470c1f6-2b1e-4c3a-9a55-0e1f2a3b4c5d",
                    "order-artifacts",
                    "order-service-1.9.0-SNAPSHOT.jar",
                    "order-service",
                    "1.9.0-SNAPSHOT",
                    true,
                    48_536_920L,
                    SHA256),
                null),
            summary);
        verifyNoInteractions(githubTriggerDao);
    }

    /** Webhook 触发的执行带着它的事件。 */
    @Test
    void aWebhookBuildCarriesItsEvent() {
        when(pipelineConfigDao.findAllById(List.of(2L)))
            .thenReturn(List.of(pipeline(2L, "github-release", TriggerOrigin.GITHUB)));
        when(githubTriggerDao.findByPipelineBuildIdIn(List.of(201L)))
            .thenReturn(
                List.of(
                    githubTrigger(201L, "delivery-1")
                        .setEventType("pull_request")
                        .setAction("synchronize")
                        .setSourceBranch("feature/login")
                        .setTargetBranch("main")
                        .setHeadSha("4b825dc642cb6eb9a060e54bf8d69288fbee4904")));

        BuildSummary summary =
            assembler.assemble(List.of(build(201L, 2L, BuildStatus.RUNNING))).getFirst();

        assertEquals(BuildTriggerKind.WEBHOOK, summary.triggerKind());
        assertEquals(
            new BuildSummary.Github(
                "pull_request",
                "synchronize",
                "feature/login",
                "main",
                "4b825dc642cb6eb9a060e54bf8d69288fbee4904"),
            summary.github());
        assertNull(summary.artifact());
        verifyNoInteractions(artifactTriggerDao);
    }

    /** 手动执行 GitHub 流水线也有一行触发记录，但没有 deliveryId：没有事件，是手动执行。 */
    @Test
    void aManualRunOfAGithubPipelineHasNoEvent() {
        when(pipelineConfigDao.findAllById(List.of(2L)))
            .thenReturn(List.of(pipeline(2L, "github-release", TriggerOrigin.GITHUB)));
        when(githubTriggerDao.findByPipelineBuildIdIn(List.of(202L)))
            .thenReturn(List.of(githubTrigger(202L, null)));

        BuildSummary summary =
            assembler.assemble(List.of(build(202L, 2L, BuildStatus.PENDING))).getFirst();

        assertEquals(BuildTriggerKind.MANUAL, summary.triggerKind());
        assertNull(summary.github());
        assertNull(summary.artifact());
    }

    /** VOLCANO 的执行没有触发信息可返回，两张触发表都不读。时间是 NULL 的仍然是 null。 */
    @Test
    void aVolcanoBuildHasNoTriggerDetails() {
        when(pipelineConfigDao.findAllById(List.of(3L)))
            .thenReturn(List.of(pipeline(3L, "legacy-volcano", TriggerOrigin.VOLCANO)));

        BuildSummary summary =
            assembler.assemble(List.of(build(301L, 3L, BuildStatus.PENDING))).getFirst();

        assertEquals(TriggerOrigin.VOLCANO, summary.triggerOrigin());
        assertEquals(BuildTriggerKind.MANUAL, summary.triggerKind());
        assertNull(summary.artifact());
        assertNull(summary.github());
        assertNull(summary.createdAt());
        assertNull(summary.startedAt());
        assertNull(summary.finishedAt());
        verifyNoInteractions(artifactTriggerDao, githubTriggerDao);
    }

    /** 几个流水线的执行混在一起：每张表只读一次，结果的顺序与传入的相同。 */
    @Test
    void keepsTheOrderOfTheBuilds() {
        List<PipelineBuild> builds =
            List.of(
                build(301L, 3L, BuildStatus.PENDING),
                build(101L, 1L, BuildStatus.SUCCESS),
                build(201L, 2L, BuildStatus.FAILURE),
                build(102L, 1L, BuildStatus.RUNNING));
        when(pipelineConfigDao.findAllById(List.of(3L, 1L, 2L)))
            .thenReturn(
                List.of(
                    pipeline(1L, "order-service-release", TriggerOrigin.ARTIFACT),
                    pipeline(2L, "github-release", TriggerOrigin.GITHUB),
                    pipeline(3L, "legacy-volcano", TriggerOrigin.VOLCANO)));
        when(artifactTriggerDao.findByPipelineBuildIdIn(List.of(101L, 102L)))
            .thenReturn(List.of(artifactTrigger(102L), artifactTrigger(101L)));
        when(githubTriggerDao.findByPipelineBuildIdIn(List.of(201L)))
            .thenReturn(List.of(githubTrigger(201L, "delivery-2").setEventType("push")));

        List<BuildSummary> summaries = assembler.assemble(builds);

        assertEquals(
            List.of(301L, 101L, 201L, 102L), summaries.stream().map(BuildSummary::id).toList());
        assertEquals(
            List.of(
                "legacy-volcano", "order-service-release", "github-release",
                "order-service-release"),
            summaries.stream().map(BuildSummary::pipelineName).toList());
        assertEquals(
            List.of(
                BuildTriggerKind.MANUAL,
                BuildTriggerKind.MANUAL,
                BuildTriggerKind.WEBHOOK,
                BuildTriggerKind.MANUAL),
            summaries.stream().map(BuildSummary::triggerKind).toList());
        assertNull(summaries.get(0).artifact());
        assertEquals("order-service", summaries.get(1).artifact().uploadName());
        assertEquals("push", summaries.get(2).github().eventType());
        assertEquals("order-service", summaries.get(3).artifact().uploadName());
    }

    /** 流水线那一行不在了（不会发生，流水线不能删除）：名称是空字符串，没有触发信息。 */
    @Test
    void aBuildWhosePipelineIsMissingHasAnEmptyName() {
        when(pipelineConfigDao.findAllById(List.of(9L))).thenReturn(List.of());

        BuildSummary summary =
            assembler.assemble(List.of(build(901L, 9L, BuildStatus.SUCCESS))).getFirst();

        assertEquals("", summary.pipelineName());
        assertNull(summary.triggerOrigin());
        assertEquals(BuildTriggerKind.MANUAL, summary.triggerKind());
        verifyNoInteractions(artifactTriggerDao, githubTriggerDao);
    }

    @Test
    void readsNothingForNoBuilds() {
        assertEquals(List.of(), assembler.assemble(List.of()));

        verifyNoInteractions(pipelineConfigDao, artifactTriggerDao, githubTriggerDao);
    }

    private static PipelineBuild build(Long id, Long pipelineId, BuildStatus status) {
        return new PipelineBuild()
            .setId(id)
            .setPipelineID(pipelineId)
            .setPipelineStatus(status)
            .setExecutionAttempt(0);
    }

    private static PipelineModel pipeline(Long id, String name, TriggerOrigin origin) {
        return new PipelineModel()
            .setId(id)
            .setPipelineUUID("p".repeat(64))
            .setPipelineName(name)
            .setTriggerMode(TriggerModel.MANUAL)
            .setTriggerMatch(TriggerMatch.ACCURATE)
            .setTriggerOrigin(origin);
    }

    private static ArtifactTriggerEntity artifactTrigger(Long pipelineBuildId) {
        return new ArtifactTriggerEntity()
            .setPipelineId(1L)
            .setPipelineBuildId(pipelineBuildId)
            .setRepositoryId("d470c1f6-2b1e-4c3a-9a55-0e1f2a3b4c5d")
            .setRepositoryName("order-artifacts")
            .setArtifactName("order-service-1.9.0-SNAPSHOT.jar")
            .setUploadName("order-service")
            .setVersion("1.9.0-SNAPSHOT")
            .setExtension("jar")
            .setSnapshot(true)
            .setSizeBytes(48_536_920L)
            .setSha256(SHA256)
            .setUploadedAt(LocalDateTime.parse("2026-12-23T02:59:00"))
            .setSelectedBy("")
            .setCreatedAt(LocalDateTime.parse("2026-12-23T03:00:00.000001"));
    }

    private static GithubTriggerEntity githubTrigger(Long pipelineBuildId, String deliveryId) {
        return new GithubTriggerEntity()
            .setDeliveryId(deliveryId)
            .setPipelineId(2L)
            .setPipelineBuildId(pipelineBuildId)
            .setGithubRepoURL("https://github.com/octo/demo")
            .setLegacyRecord(false)
            .setCreatedAt(LocalDateTime.parse("2026-12-23T03:00:00"));
    }
}
