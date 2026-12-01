package firefly.service.outbox;

import firefly.bean.dto.message.KafkaBusinessMessage;
import firefly.bean.dto.message.TriggerJobMessage;
import firefly.bean.dto.message.TriggerPipelineMessage;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.bean.dto.message.TriggerStageMessage;
import firefly.github.message.GitHubWebhookMessage;

/**
 * 为消息所代表的业务执行构建稳定的 Kafka key。这个 key 刻意不包含状态和消息 UUID：
 * 同一次构建尝试的事件留在同一个分区并保持顺序，而互不相关的构建仍可以并行消费。
 */
public final class BusinessMessageKey {

    private BusinessMessageKey() {
    }

    public static String from(KafkaBusinessMessage message) {
        if (message instanceof TriggerPipelineMessage pipeline) {
            return key("pipeline", pipeline.getPipelineBuildID(), pipeline.getExecutionAttempt());
        }
        if (message instanceof TriggerStageMessage stage) {
            return key("stage", stage.getStageBuildID(), stage.getExecutionAttempt());
        }
        if (message instanceof TriggerJobMessage job) {
            return key("job", job.getJobBuildID(), job.getExecutionAttempt());
        }
        if (message instanceof TriggerPluginMessage plugin) {
            return key("plugin", plugin.getPluginBuildID(), plugin.getExecutionAttempt());
        }
        if (message instanceof GitHubWebhookMessage github) {
            return "github-delivery:" + github.getDeliveryId();
        }
        throw new IllegalArgumentException(
            "Unsupported Kafka business message: " + message.getClass().getName());
    }

    private static String key(String category, Long buildID, Integer executionAttempt) {
        return category + ":" + buildID + ":" + executionAttempt;
    }
}
