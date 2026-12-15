package firefly.artifact.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 制品库服务"可选制品"接口的响应：可选范围（最近 limit 个）之内的一页制品，以及所属的制品库。
 *
 * @param limit 这次请求使用的范围大小
 * @param total 可选范围内的制品数量，不超过 limit
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SelectableArtifactsPage(
    ArtifactRepositoryRef repository,
    int limit,
    List<SelectableArtifact> items,
    int page,
    int size,
    long total) {

}
