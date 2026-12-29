package firefly.query.controller;

import firefly.query.dto.DeployLock;
import firefly.query.dto.PageResponse;
import firefly.query.dto.PipelineDetail;
import firefly.query.dto.PipelineSummary;
import firefly.query.service.PipelineQueryService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 流水线的只读接口，给控制台用：列表、详情和部署锁。创建和执行仍然走原来的接口。
 *
 * <p>参数格式和取值范围不对时是 Spring 默认的 400；业务错误是 {code, message, timestamp}。响应里没有
 * AK/SK、GitHub 的令牌和密钥，也没有预签名地址。
 */
@RestController
public class PipelineQueryController {

    private final PipelineQueryService queryService;

    public PipelineQueryController(PipelineQueryService queryService) {
        this.queryService = queryService;
    }

    /** 全部流水线中的一页，新建的在前，每条带着触发源、Stage 和 Job 的数量，以及最近的一次执行。 */
    @GetMapping("/api/pipelines")
    public PageResponse<PipelineSummary> list(
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return queryService.list(page, size);
    }

    /**
     * 一条流水线和它全部的 Stage、Job 配置。stageConfigs 与 GET /pipeline?uuid= 返回的相同。流水线不存在时
     * 返回 404 PIPELINE_NOT_FOUND。
     */
    @GetMapping("/api/pipelines/{pipelineId}")
    public PipelineDetail get(@PathVariable Long pipelineId) {
        return queryService.get(pipelineId);
    }

    /**
     * 这条流水线的部署 Job 现在被谁占着：同一个实例上的同一个应用，有一次正在运行的执行已经发出、或者正在
     * 发出部署命令。这是一个近似，真正的锁是目标机上部署脚本拿的主机锁。流水线不存在时返回 404
     * PIPELINE_NOT_FOUND。
     */
    @GetMapping("/api/pipelines/{pipelineId}/deploy-locks")
    public List<DeployLock> deployLocks(@PathVariable Long pipelineId) {
        return queryService.deployLocks(pipelineId);
    }
}
