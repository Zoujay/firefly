package firefly.bean.dto.message;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.time.Instant;

/**
 * ARTIFACT 触发源的触发消息：建单事务开始之前从制品库服务取回的所选制品。
 *
 * <p>它只在建单事务里从触发源传到 ArtifactTrigger，由后者写成 artifact_trigger 里的快照，不进入
 * Kafka：发往 Kafka 的 TriggerPipelineMessage 仍然只带构建 ID。
 */
@EqualsAndHashCode(callSuper = true)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Accessors(chain = true)
public class ArtifactMessageEntity extends BaseMessage {

    /** 制品库的 public_id。 */
    private String repositoryId;
    private String repositoryName;
    private String artifactName;
    private String uploadName;
    private String version;
    private String extension;
    private Boolean snapshot;
    private Long sizeBytes;
    private String sha256;
    private Instant uploadedAt;
}
