package firefly.artifact.dto;

import java.util.List;

/**
 * "流水线可选制品"接口的响应：这条流水线执行时可以选择的制品里的一页。
 *
 * @param repository 流水线创建时选定的制品库
 * @param uploadName 触发源限定的上传名；没有限定时为空字符串
 * @param selectableLimit 可选范围的大小，也就是配置项 firefly.artifact.trigger.selectable-limit
 * @param page 页码，从 1 开始
 * @param total 可选范围内的制品数量，不超过 selectableLimit
 */
public record PipelineSelectableArtifactsResponse(
    ArtifactRepositoryRef repository,
    String uploadName,
    int selectableLimit,
    List<SelectableArtifact> items,
    int page,
    int size,
    long total) {

}
