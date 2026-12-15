package firefly.artifact.controller;

import firefly.artifact.dto.ArtifactResponse;
import firefly.artifact.dto.PageResponse;
import firefly.artifact.service.ArtifactQueryService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 制品列表和制品详情。没有下载制品内容的接口：部署时由虚拟机用预签名地址直接从 TOS 拉取。 */
@RestController
@RequestMapping("/api/artifacts/repositories/{repositoryId}/artifacts")
public class ArtifactController {

    private final ArtifactQueryService queryService;

    public ArtifactController(ArtifactQueryService queryService) {
        this.queryService = queryService;
    }

    /** 制品库下的全部制品，按上传时间倒序；不受"最近 N 个"的限制。 */
    @GetMapping
    public PageResponse<ArtifactResponse> list(
        @PathVariable String repositoryId,
        @RequestParam(required = false) String uploadName,
        @RequestParam(defaultValue = PageParams.DEFAULT_PAGE) @Min(1) int page,
        @RequestParam(defaultValue = PageParams.DEFAULT_SIZE) @Min(1) @Max(PageParams.MAX_SIZE)
        int size) {
        return queryService.list(repositoryId, uploadName, page, size);
    }

    @GetMapping("/{artifactName}")
    public ArtifactResponse get(
        @PathVariable String repositoryId, @PathVariable String artifactName) {
        return queryService.get(repositoryId, artifactName);
    }
}
