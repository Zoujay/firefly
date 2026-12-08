package firefly.service.trigger;

import static firefly.constant.KafkaConfiguration.PIPELINE_TOPIC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.bean.dto.message.ArtifactMessageEntity;
import firefly.bean.dto.message.TriggerPipelineMessage;
import firefly.bean.dto.message.VolcanoMessageEntity;
import firefly.constant.BuildStatus;
import firefly.constant.TriggerOrigin;
import firefly.service.messagecenter.BusinessMessageUUID;
import firefly.service.outbox.OutboxService;
import firefly.service.trigger.impl.ArtifactTrigger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@ExtendWith(MockitoExtension.class)
class ArtifactTriggerTests {

    private static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    private static final String SHA256 = "a".repeat(64);

    @Mock
    private ArtifactTriggerDao artifactTriggerDao;

    @Mock
    private OutboxService outboxService;

    private ArtifactTrigger artifactTrigger;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T08:00:00.987654321Z"), ZoneOffset.UTC);
        artifactTrigger = new ArtifactTrigger(artifactTriggerDao, clock);
        ReflectionTestUtils.setField(artifactTrigger, "outboxService", outboxService);
    }

    @Test
    void handlesTheArtifactTriggerOrigin() {
        assertEquals(TriggerOrigin.ARTIFACT, artifactTrigger.getTriggerOrigin());
        assertEquals(ArtifactMessageEntity.class, artifactTrigger.getMessageType());
    }

    @Test
    void savesTheSelectedArtifactAsTheSnapshotOfTheBuild() {
        when(artifactTriggerDao.save(any(ArtifactTriggerEntity.class)))
            .thenAnswer(invocation -> withID(invocation.getArgument(0), 303L));

        artifactTrigger.dispatch(message());

        ArgumentCaptor<ArtifactTriggerEntity> captor =
            ArgumentCaptor.forClass(ArtifactTriggerEntity.class);
        verify(artifactTriggerDao).save(captor.capture());
        ArtifactTriggerEntity snapshot = captor.getValue();
        assertEquals(1001L, snapshot.getPipelineId());
        assertEquals(2002L, snapshot.getPipelineBuildId());
        assertEquals(REPOSITORY_ID, snapshot.getRepositoryId());
        assertEquals("demo", snapshot.getRepositoryName());
        assertEquals("order-service-1.9.0-SNAPSHOT.jar", snapshot.getArtifactName());
        assertEquals("order-service", snapshot.getUploadName());
        assertEquals("1.9.0-SNAPSHOT", snapshot.getVersion());
        assertEquals("jar", snapshot.getExtension());
        assertEquals(Boolean.TRUE, snapshot.getSnapshot());
        assertEquals(48_211_736L, snapshot.getSizeBytes());
        assertEquals(SHA256, snapshot.getSha256());
        // 时间按 UTC 保存，截到微秒。
        assertEquals(
            LocalDateTime.of(2026, 12, 8, 7, 30, 0, 123_456_000), snapshot.getUploadedAt());
        assertEquals(LocalDateTime.of(2026, 12, 8, 8, 0, 0, 987_654_000), snapshot.getCreatedAt());
        // 有身份来源之前写空字符串。
        assertEquals("", snapshot.getSelectedBy());
    }

    /** 制品信息不进入 Kafka：发出去的消息仍然只带构建 ID，插件按构建 ID 取快照。 */
    @Test
    void publishesAPipelineMessageThatOnlyCarriesIds() {
        when(artifactTriggerDao.save(any(ArtifactTriggerEntity.class)))
            .thenAnswer(invocation -> withID(invocation.getArgument(0), 303L));
        ArtifactMessageEntity message = message();

        artifactTrigger.dispatch(message);

        assertEquals(303L, message.getTriggerID());
        ArgumentCaptor<TriggerPipelineMessage> captor =
            ArgumentCaptor.forClass(TriggerPipelineMessage.class);
        verify(outboxService).enqueue(eq(PIPELINE_TOPIC), captor.capture());
        TriggerPipelineMessage pipelineMessage = captor.getValue();
        assertEquals(
            new TriggerPipelineMessage()
                .setPipelineID(1001L)
                .setPipelineBuildID(2002L)
                .setExecutionAttempt(0)
                .setBuildStatus(BuildStatus.RUNNING)
                .setMessageUUID(BusinessMessageUUID.pipeline(2002L, 0, BuildStatus.RUNNING)),
            pipelineMessage);
    }

    @Test
    void rejectsAMessageOfAnotherTriggerOrigin() {
        VolcanoMessageEntity message = new VolcanoMessageEntity();
        message.setTriggerOrigin(TriggerOrigin.VOLCANO).setPipelineID(1001L).setPipelineBuildID(2L);

        assertThrows(IllegalArgumentException.class, () -> artifactTrigger.dispatch(message));

        verifyNoInteractions(artifactTriggerDao, outboxService);
    }

    private static ArtifactMessageEntity message() {
        ArtifactMessageEntity message =
            new ArtifactMessageEntity()
                .setRepositoryId(REPOSITORY_ID)
                .setRepositoryName("demo")
                .setArtifactName("order-service-1.9.0-SNAPSHOT.jar")
                .setUploadName("order-service")
                .setVersion("1.9.0-SNAPSHOT")
                .setExtension("jar")
                .setSnapshot(true)
                .setSizeBytes(48_211_736L)
                .setSha256(SHA256)
                .setUploadedAt(Instant.parse("2026-12-08T07:30:00.123456Z"));
        message
            .setTriggerOrigin(TriggerOrigin.ARTIFACT)
            .setPipelineID(1001L)
            .setPipelineBuildID(2002L)
            .setExecutionAttempt(0);
        return message;
    }

    private static ArtifactTriggerEntity withID(ArtifactTriggerEntity entity, Long id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }
}
