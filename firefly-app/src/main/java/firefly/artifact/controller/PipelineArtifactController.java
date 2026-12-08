package firefly.artifact.controller;

import firefly.artifact.dto.PipelineSelectableArtifactsResponse;
import firefly.artifact.service.PipelineArtifactService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 流水线可选制品接口，给执行页面用。 */
@RestController
public class PipelineArtifactController {

    private final PipelineArtifactService pipelineArtifactService;

    public PipelineArtifactController(PipelineArtifactService pipelineArtifactService) {
        this.pipelineArtifactService = pipelineArtifactService;
    }

    /**
     * 这条流水线执行时可以选择的制品：它的制品库里最近 N 个制品中的一页，按上传时间倒序。
     *
     * <p>它和手动执行时的校验使用同一个范围：列表里没有的制品，提交时也不会被接受。
     */
    @GetMapping("/api/pipelines/{pipelineId}/selectable-artifacts")
    public PipelineSelectableArtifactsResponse listSelectable(
        @PathVariable Long pipelineId,
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return pipelineArtifactService.listSelectable(pipelineId, page, size);
    }
}
