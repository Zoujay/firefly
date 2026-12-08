package firefly.artifact.dto;

import java.util.List;

/**
 * "可选制品"接口的响应：可选范围（最近 limit 个）之内的一页制品，以及所属的制品库。
 *
 * @param limit 本次请求使用的范围大小
 * @param total 可选范围内的制品数量，不超过 limit
 */
public record SelectableArtifactsResponse(
    RepositoryRef repository,
    int limit,
    List<ArtifactResponse> items,
    int page,
    int size,
    long total) {

}
