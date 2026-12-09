package firefly.artifact.service;

import firefly.artifact.model.ArtifactTriggerEntity;

/**
 * 一次构建所选制品的快照，也就是触发那一刻的内容。
 *
 * <p>上传名和扩展名单独给出，是为了让部署脚本可以使用不随版本变化的文件名，例如
 * {@code order-service.jar}。制品库只给出扩展名，怎么处理（解压还是作为单个文件交付）由部署
 * 插件决定。
 *
 * @param extension 不带开头的点，例如 jar、tar.gz；没有扩展名的二进制是空字符串
 * @param triggerId 触发记录（artifact_trigger）的 ID
 */
public record SelectedArtifact(
    String repositoryName,
    String artifactName,
    String uploadName,
    String version,
    String extension,
    boolean snapshot,
    long sizeBytes,
    String sha256,
    Long triggerId) {

    public static SelectedArtifact from(ArtifactTriggerEntity trigger) {
        return new SelectedArtifact(
            trigger.getRepositoryName(),
            trigger.getArtifactName(),
            trigger.getUploadName(),
            trigger.getVersion(),
            trigger.getExtension(),
            Boolean.TRUE.equals(trigger.getSnapshot()),
            trigger.getSizeBytes(),
            trigger.getSha256(),
            trigger.getId());
    }
}
