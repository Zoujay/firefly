package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.dto.DownloadUrlResult;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactTriggerEntity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class ArtifactDeliveryServiceImplTests {

    private static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    private static final String SHA256 = "a".repeat(64);
    private static final String URL =
        "https://firefly-artifacts.tos-cn-beijing.volces.com/demo/order-service-1.8.2.jar"
            + "?X-Tos-Signature=0f1e2d3c";

    @Mock
    private ArtifactTriggerDao artifactTriggerDao;

    @Mock
    private ArtifactServiceClient artifactServiceClient;

    private ArtifactDeliveryService deliveryService;

    @BeforeEach
    void setUp() {
        deliveryService =
            new ArtifactDeliveryServiceImpl(artifactTriggerDao, artifactServiceClient);
    }

    @Test
    void findsTheSnapshotOfTheBuild() {
        when(artifactTriggerDao.findByPipelineBuildId(2002L)).thenReturn(Optional.of(snapshot()));

        SelectedArtifact artifact = deliveryService.findSelectedArtifact(2002L).orElseThrow();

        assertEquals(
            new SelectedArtifact(
                "demo",
                "order-service-1.8.2.jar",
                "order-service",
                "1.8.2",
                "jar",
                false,
                48_211_736L,
                SHA256,
                303L),
            artifact);
        verifyNoInteractions(artifactServiceClient);
    }

    /** 构建不是由制品库触发时没有快照。 */
    @Test
    void findsNothingForABuildThatWasNotTriggeredByAnArtifactRepository() {
        when(artifactTriggerDao.findByPipelineBuildId(9L)).thenReturn(Optional.empty());

        assertTrue(deliveryService.findSelectedArtifact(9L).isEmpty());
    }

    @Test
    void prepareDownloadAsksWithTheChecksumAndSizeOfTheSnapshot() {
        when(artifactTriggerDao.findByPipelineBuildId(2002L)).thenReturn(Optional.of(snapshot()));
        Instant expiresAt = Instant.parse("2026-12-08T08:10:00Z");
        when(artifactServiceClient.createDownloadUrl(
                REPOSITORY_ID, "order-service-1.8.2.jar", SHA256, 48_211_736L))
            .thenReturn(new DownloadUrlResult(URL, expiresAt, Map.of("If-Match", "\"etag\"")));

        ArtifactDownload download = deliveryService.prepareDownload(2002L);

        assertEquals(URL, download.url());
        assertEquals(expiresAt, download.expiresAt());
        assertEquals(Map.of("If-Match", "\"etag\""), download.headers());
        // 制品名、大小和 SHA-256 来自快照：虚拟机下载之后按它们校验。
        assertEquals("order-service-1.8.2.jar", download.artifactName());
        assertEquals(48_211_736L, download.sizeBytes());
        assertEquals(SHA256, download.sha256());
        verify(artifactServiceClient)
            .createDownloadUrl(REPOSITORY_ID, "order-service-1.8.2.jar", SHA256, 48_211_736L);
    }

    /** 制品库服务返回的错误码原样成为失败原因。 */
    @Test
    void prepareDownloadFailsWithTheErrorCodeOfTheArtifactService() {
        when(artifactTriggerDao.findByPipelineBuildId(2002L)).thenReturn(Optional.of(snapshot()));
        ArtifactException overwritten =
            new ArtifactException(
                HttpStatus.CONFLICT, "ARTIFACT_OVERWRITTEN", "uploaded again after selection");
        when(artifactServiceClient.createDownloadUrl(
                REPOSITORY_ID, "order-service-1.8.2.jar", SHA256, 48_211_736L))
            .thenThrow(overwritten);

        ArtifactException exception =
            assertThrows(ArtifactException.class, () -> deliveryService.prepareDownload(2002L));

        assertEquals("ARTIFACT_OVERWRITTEN", exception.getCode());
        assertEquals(409, exception.getStatus().value());
        assertEquals("uploaded again after selection", exception.getMessage());
    }

    @Test
    void prepareDownloadFailsForABuildWithoutASnapshot() {
        when(artifactTriggerDao.findByPipelineBuildId(9L)).thenReturn(Optional.empty());

        IllegalStateException exception =
            assertThrows(IllegalStateException.class, () -> deliveryService.prepareDownload(9L));

        assertEquals(
            "Pipeline build 9 was not triggered by an artifact repository",
            exception.getMessage());
        verifyNoInteractions(artifactServiceClient);
    }

    /** 取下载地址是一次远程调用：在事务里调用时立即报错，连快照都不读。 */
    @Test
    void prepareDownloadRefusesToRunInsideATransaction() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThrows(IllegalStateException.class, () -> deliveryService.prepareDownload(2002L));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verifyNoInteractions(artifactTriggerDao, artifactServiceClient);
    }

    private static ArtifactTriggerEntity snapshot() {
        ArtifactTriggerEntity snapshot =
            new ArtifactTriggerEntity()
                .setPipelineId(1001L)
                .setPipelineBuildId(2002L)
                .setRepositoryId(REPOSITORY_ID)
                .setRepositoryName("demo")
                .setArtifactName("order-service-1.8.2.jar")
                .setUploadName("order-service")
                .setVersion("1.8.2")
                .setExtension("jar")
                .setSnapshot(false)
                .setSizeBytes(48_211_736L)
                .setSha256(SHA256)
                .setUploadedAt(LocalDateTime.of(2026, 12, 8, 7, 30))
                .setSelectedBy("")
                .setCreatedAt(LocalDateTime.of(2026, 12, 8, 8, 0));
        ReflectionTestUtils.setField(snapshot, "id", 303L);
        return snapshot;
    }
}
