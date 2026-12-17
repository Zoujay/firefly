package firefly.volcano.controller;

import firefly.volcano.dto.VolcanoDeploymentsResponse;
import firefly.volcano.service.VolcanoDeploymentQueryService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 查询部署结果。执行和重试仍然走流水线自己的接口。 */
@RestController
public class VolcanoDeploymentController {

    private final VolcanoDeploymentQueryService queryService;

    public VolcanoDeploymentController(VolcanoDeploymentQueryService queryService) {
        this.queryService = queryService;
    }

    /** 一次构建里每个部署 Job 每次尝试的结果。 */
    @GetMapping("/pipeline-builds/{pipelineBuildID}/deployments")
    public VolcanoDeploymentsResponse getDeployments(@PathVariable Long pipelineBuildID) {
        return queryService.getDeployments(pipelineBuildID);
    }
}
