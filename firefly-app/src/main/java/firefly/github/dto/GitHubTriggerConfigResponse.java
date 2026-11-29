package firefly.github.dto;

public record GitHubTriggerConfigResponse(
    Long pipelineId, String subscriptionId, Boolean enabled, String disabledReason) {

}
