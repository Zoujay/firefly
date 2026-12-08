package firefly.artifact.controller;

import firefly.artifact.dto.DownloadUrlRequest;
import firefly.artifact.dto.DownloadUrlResponse;
import firefly.artifact.dto.SelectableArtifactsResponse;
import firefly.artifact.dto.SelectedArtifactResponse;
import firefly.artifact.service.ArtifactDownloadService;
import firefly.artifact.service.ArtifactQueryService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 只给流水线服务调用的三个接口。
 *
 * <p>下载地址接口会交出预签名地址。这些接口目前和其他接口一样没有鉴权，上线前必须受保护
 * （设计文档第 17 节的待确定事项）。
 */
@RestController
@RequestMapping("/internal/artifacts/repositories/{repositoryId}")
public class ArtifactInternalController {

    private final ArtifactQueryService queryService;
    private final ArtifactDownloadService downloadService;

    public ArtifactInternalController(
        ArtifactQueryService queryService, ArtifactDownloadService downloadService) {
        this.queryService = queryService;
        this.downloadService = downloadService;
    }

    /**
     * 可选制品：最近 limit 个制品里的一页。
     *
     * @param limit 可选范围的大小，由流水线服务从自己的配置里带过来
     * @param uploadName 流水线触发源限定的上传名；给出时范围只在这个上传名的制品里算
     */
    @GetMapping("/selectable-artifacts")
    public SelectableArtifactsResponse listSelectable(
        @PathVariable String repositoryId,
        @RequestParam @Min(1) int limit,
        @RequestParam(required = false) String uploadName,
        @RequestParam(defaultValue = PageParams.DEFAULT_PAGE) @Min(1) int page,
        @RequestParam(defaultValue = PageParams.DEFAULT_SIZE) @Min(1) @Max(PageParams.MAX_SIZE)
        int size) {
        return queryService.listSelectable(repositoryId, limit, uploadName, page, size);
    }

    /** 所选制品：核对这个制品此刻能不能被选中，能的话返回它此刻的信息。 */
    @GetMapping("/selectable-artifacts/{artifactName}")
    public SelectedArtifactResponse getSelectable(
        @PathVariable String repositoryId,
        @PathVariable String artifactName,
        @RequestParam @Min(1) int limit,
        @RequestParam(required = false) String uploadName) {
        return queryService.getSelectable(repositoryId, artifactName, limit, uploadName);
    }

    /** 下载地址：核对通过后返回预签名地址、过期时间和下载时必须带上的请求头。 */
    @PostMapping("/artifacts/{artifactName}/download-url")
    public DownloadUrlResponse createDownloadUrl(
        @PathVariable String repositoryId,
        @PathVariable String artifactName,
        @Valid @RequestBody DownloadUrlRequest request) {
        return downloadService.createDownloadUrl(
            repositoryId, artifactName, request.sha256(), request.sizeBytes());
    }
}
