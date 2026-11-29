package firefly.github.controller;

import firefly.github.dto.GitHubTriggerConfigResponse;
import firefly.github.service.GitHubTriggerConfigService;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/github")
public class GitHubTriggerConfigController {

    private final GitHubTriggerConfigService triggerConfigService;

    public GitHubTriggerConfigController(GitHubTriggerConfigService triggerConfigService) {
        this.triggerConfigService = triggerConfigService;
    }

    @PostMapping("/pipelines/{pipelineId}/trigger/enable")
    public GitHubTriggerConfigResponse enable(@PathVariable Long pipelineId) {
        return triggerConfigService.enable(pipelineId);
    }
}
