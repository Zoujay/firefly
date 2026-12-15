package firefly.service.trigger.impl;

import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.bean.dto.message.ArtifactMessageEntity;
import firefly.constant.TriggerOrigin;
import firefly.service.trigger.AbstractTrigger;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * ARTIFACT 触发源的触发记录：把建单事务开始之前取回的所选制品写成 artifact_trigger 里的快照。
 *
 * <p>这一步在建单事务里，只访问流水线服务自己的数据库。
 */
@Service
public class ArtifactTrigger extends AbstractTrigger<ArtifactTriggerEntity, ArtifactMessageEntity> {

    private final ArtifactTriggerDao artifactTriggerDao;
    private final Clock clock;

    public ArtifactTrigger(ArtifactTriggerDao artifactTriggerDao, Clock clock) {
        this.artifactTriggerDao = artifactTriggerDao;
        this.clock = clock;
    }

    @Override
    public TriggerOrigin getTriggerOrigin() {
        return TriggerOrigin.ARTIFACT;
    }

    @Override
    public Class<ArtifactMessageEntity> getMessageType() {
        return ArtifactMessageEntity.class;
    }

    @Override
    protected ArtifactTriggerEntity saveRealTrigger(ArtifactMessageEntity message) {
        ArtifactTriggerEntity trigger =
            new ArtifactTriggerEntity()
                .setPipelineId(message.getPipelineID())
                .setPipelineBuildId(message.getPipelineBuildID())
                .setRepositoryId(message.getRepositoryId())
                .setRepositoryName(message.getRepositoryName())
                .setArtifactName(message.getArtifactName())
                .setUploadName(message.getUploadName())
                .setVersion(message.getVersion())
                .setExtension(message.getExtension())
                .setSnapshot(message.getSnapshot())
                .setSizeBytes(message.getSizeBytes())
                .setSha256(message.getSha256())
                .setUploadedAt(utc(message.getUploadedAt()))
                // 有身份来源之前写空字符串。
                .setSelectedBy("")
                .setCreatedAt(utc(clock.instant()));
        return artifactTriggerDao.save(trigger);
    }

    /** 落库用的时间：UTC，截到微秒，与 DATETIME(6) 的精度一致。 */
    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
