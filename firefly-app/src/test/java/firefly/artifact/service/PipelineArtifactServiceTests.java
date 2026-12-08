package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.config.ArtifactClientProperties;
import firefly.artifact.dao.ArtifactTriggerConfigDao;
import firefly.artifact.dto.ArtifactRepositoryRef;
import firefly.artifact.dto.PipelineSelectableArtifactsResponse;
import firefly.artifact.dto.SelectableArtifact;
import firefly.artifact.dto.SelectableArtifactsPage;
import firefly.artifact.dto.SelectedArtifactInfo;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactTriggerConfigEntity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class PipelineArtifactServiceTests {

    private static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    private static final ArtifactRepositoryRef REPOSITORY =
        new ArtifactRepositoryRef(REPOSITORY_ID, "demo", "JAVA");
    private static final int LIMIT = 7;

    @Mock
    private ArtifactTriggerConfigDao triggerConfigDao;

    @Mock
    private ArtifactServiceClient artifactServiceClient;

    private PipelineArtifactService service;

    @BeforeEach
    void setUp() {
        ArtifactClientProperties properties = new ArtifactClientProperties();
        properties.getTrigger().setSelectableLimit(LIMIT);
        service = new PipelineArtifactService(triggerConfigDao, artifactServiceClient, properties);
    }

    @Test
    void listsWithTheRepositoryTheUploadNameAndTheLimitOfThePipeline() {
        givenTriggerConfig(1001L, "order-service");
        SelectableArtifact artifact =
            new SelectableArtifact(
                "order-service-1.8.2.jar",
                "order-service",
                "1.8.2",
                false,
                1024L,
                "a".repeat(64),
                Instant.parse("2026-12-08T08:00:00Z"),
                "");
        when(artifactServiceClient.listSelectableArtifacts(
                REPOSITORY_ID, "order-service", LIMIT, 2, 5))
            .thenReturn(
                new SelectableArtifactsPage(REPOSITORY, LIMIT, List.of(artifact), 2, 5, 6));

        PipelineSelectableArtifactsResponse response = service.listSelectable(1001L, 2, 5);

        assertEquals(REPOSITORY, response.repository());
        assertEquals("order-service", response.uploadName());
        assertEquals(LIMIT, response.selectableLimit());
        assertEquals(List.of(artifact), response.items());
        assertEquals(2, response.page());
        assertEquals(5, response.size());
        assertEquals(6, response.total());
    }

    /** 没有限定上传名时，响应里的上传名是空字符串。 */
    @Test
    void listsTheWholeRepositoryWhenThePipelineIsNotRestricted() {
        givenTriggerConfig(1001L, "");
        when(artifactServiceClient.listSelectableArtifacts(REPOSITORY_ID, "", LIMIT, 1, 20))
            .thenReturn(new SelectableArtifactsPage(REPOSITORY, LIMIT, List.of(), 1, 20, 0));

        PipelineSelectableArtifactsResponse response = service.listSelectable(1001L, 1, 20);

        assertEquals("", response.uploadName());
        assertEquals(List.of(), response.items());
    }

    /** 提交时的核对和列表用的是同一份配置和同一个 N。 */
    @Test
    void selectsWithTheSameRepositoryUploadNameAndLimitAsTheList() {
        givenTriggerConfig(1001L, "order-service");
        SelectedArtifactInfo selected =
            new SelectedArtifactInfo(
                REPOSITORY,
                "order-service-1.8.2.jar",
                "order-service",
                "1.8.2",
                "jar",
                false,
                1024L,
                "a".repeat(64),
                Instant.parse("2026-12-08T08:00:00Z"));
        when(artifactServiceClient.getSelectableArtifact(
                REPOSITORY_ID, "order-service-1.8.2.jar", "order-service", LIMIT))
            .thenReturn(selected);

        assertSame(selected, service.select(1001L, "order-service-1.8.2.jar"));

        verify(artifactServiceClient)
            .getSelectableArtifact(
                REPOSITORY_ID, "order-service-1.8.2.jar", "order-service", LIMIT);
    }

    /** 这条流水线不是 ARTIFACT 触发源，或者根本不存在：没有可选的制品库，也不去问制品库服务。 */
    @Test
    void aPipelineWithoutAnArtifactRepositoryIsNotFound() {
        when(triggerConfigDao.findByPipelineId(404L)).thenReturn(Optional.empty());

        ArtifactException onList =
            assertThrows(ArtifactException.class, () -> service.listSelectable(404L, 1, 20));
        ArtifactException onSelect =
            assertThrows(ArtifactException.class, () -> service.select(404L, "a-1.jar"));

        assertEquals(404, onList.getStatus().value());
        assertEquals("ARTIFACT_REPOSITORY_NOT_FOUND", onList.getCode());
        assertEquals(
            "Pipeline 404 has no artifact repository configured", onList.getMessage());
        assertEquals(404, onSelect.getStatus().value());
        assertEquals("ARTIFACT_REPOSITORY_NOT_FOUND", onSelect.getCode());
        verifyNoInteractions(artifactServiceClient);
    }

    private void givenTriggerConfig(Long pipelineId, String uploadName) {
        when(triggerConfigDao.findByPipelineId(pipelineId))
            .thenReturn(
                Optional.of(
                    new ArtifactTriggerConfigEntity()
                        .setId(1L)
                        .setPipelineId(pipelineId)
                        .setRepositoryId(REPOSITORY_ID)
                        .setUploadName(uploadName)));
    }
}
