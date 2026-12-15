package firefly.artifact.service;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.dao.ArtifactTriggerDao;
import firefly.artifact.dto.DownloadUrlResult;
import firefly.artifact.model.ArtifactTriggerEntity;
import firefly.artifact.support.NoTransaction;

import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 这个类有意不加 {@code @Transactional}：prepareDownload() 要调用制品库服务，必须在事务之外。读取
 * 快照是一次短读取，读完就释放连接。
 *
 * <p>预签名地址只出现在返回值里：这里不把它写进日志，也不保存。
 */
@Service
public class ArtifactDeliveryServiceImpl implements ArtifactDeliveryService {

    private final ArtifactTriggerDao artifactTriggerDao;
    private final ArtifactServiceClient artifactServiceClient;

    public ArtifactDeliveryServiceImpl(
        ArtifactTriggerDao artifactTriggerDao, ArtifactServiceClient artifactServiceClient) {
        this.artifactTriggerDao = artifactTriggerDao;
        this.artifactServiceClient = artifactServiceClient;
    }

    @Override
    public Optional<SelectedArtifact> findSelectedArtifact(Long pipelineBuildID) {
        return artifactTriggerDao
            .findByPipelineBuildId(pipelineBuildID)
            .map(SelectedArtifact::from);
    }

    @Override
    public ArtifactDownload prepareDownload(Long pipelineBuildID) {
        NoTransaction.require("Preparing the artifact download");

        // 1. 读取快照（短读取）。
        ArtifactTriggerEntity snapshot =
            artifactTriggerDao
                .findByPipelineBuildId(pipelineBuildID)
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "Pipeline build "
                                + pipelineBuildID
                                + " was not triggered by an artifact repository"));

        // 2. 带上快照里的 SHA-256 和大小去取下载地址。制品在触发之后被重新上传过的话，制品库
        //    服务会拒绝，而不是交出新内容的地址。
        DownloadUrlResult result =
            artifactServiceClient.createDownloadUrl(
                snapshot.getRepositoryId(),
                snapshot.getArtifactName(),
                snapshot.getSha256(),
                snapshot.getSizeBytes());

        // 3. 地址、过期时间和请求头来自制品库服务；制品名、大小和 SHA-256 来自快照。
        return new ArtifactDownload(
            result.url(),
            result.expiresAt(),
            result.headers(),
            snapshot.getArtifactName(),
            snapshot.getSizeBytes(),
            snapshot.getSha256());
    }
}
