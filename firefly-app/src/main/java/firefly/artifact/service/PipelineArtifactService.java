package firefly.artifact.service;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.config.ArtifactClientProperties;
import firefly.artifact.dao.ArtifactTriggerConfigDao;
import firefly.artifact.dto.PipelineSelectableArtifactsResponse;
import firefly.artifact.dto.SelectableArtifactsPage;
import firefly.artifact.dto.SelectedArtifactInfo;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactTriggerConfigEntity;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 一条流水线在执行时能选哪些制品。
 *
 * <p>给执行页面的列表，和手动执行时对所选制品的核对，都从这里走：两者用的是同一份触发源配置
 * （制品库、限定的上传名）和同一个 N，所以范围相同——列表里没有的制品，提交时也不会被接受。范围
 * 本身由制品库服务在收到请求时现算。
 *
 * <p>这个类不是事务性的：两个方法都要调用制品库服务，必须在事务之外。读取触发源配置是一次短
 * 读取，读完就释放连接。
 */
@Service
public class PipelineArtifactService {

    private final ArtifactTriggerConfigDao triggerConfigDao;
    private final ArtifactServiceClient artifactServiceClient;
    private final int selectableLimit;

    public PipelineArtifactService(
        ArtifactTriggerConfigDao triggerConfigDao,
        ArtifactServiceClient artifactServiceClient,
        ArtifactClientProperties properties) {
        this.triggerConfigDao = triggerConfigDao;
        this.artifactServiceClient = artifactServiceClient;
        this.selectableLimit = properties.getTrigger().getSelectableLimit();
    }

    /** 这条流水线执行时可以选择的制品里的一页，按上传时间倒序。 */
    public PipelineSelectableArtifactsResponse listSelectable(Long pipelineId, int page, int size) {
        ArtifactTriggerConfigEntity config = requireTriggerConfig(pipelineId);
        SelectableArtifactsPage result =
            artifactServiceClient.listSelectableArtifacts(
                config.getRepositoryId(), config.getUploadName(), selectableLimit, page, size);
        return new PipelineSelectableArtifactsResponse(
            result.repository(),
            config.getUploadName(),
            selectableLimit,
            result.items(),
            result.page(),
            result.size(),
            result.total());
    }

    /**
     * 核对这条流水线此刻能不能选这个制品，能的话返回它此刻的信息。
     *
     * <p>制品只在流水线创建时选定的制品库里查找，调用方指定不了制品库。
     */
    public SelectedArtifactInfo select(Long pipelineId, String artifactName) {
        ArtifactTriggerConfigEntity config = requireTriggerConfig(pipelineId);
        return artifactServiceClient.getSelectableArtifact(
            config.getRepositoryId(), artifactName, config.getUploadName(), selectableLimit);
    }

    private ArtifactTriggerConfigEntity requireTriggerConfig(Long pipelineId) {
        return triggerConfigDao
            .findByPipelineId(pipelineId)
            .orElseThrow(
                () ->
                    new ArtifactException(
                        HttpStatus.NOT_FOUND,
                        ArtifactErrorCodes.REPOSITORY_NOT_FOUND,
                        "Pipeline " + pipelineId + " has no artifact repository configured"));
    }
}
