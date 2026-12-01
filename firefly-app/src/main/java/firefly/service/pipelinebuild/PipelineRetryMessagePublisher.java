package firefly.service.pipelinebuild;

import firefly.bean.dto.message.TriggerStageMessage;
import firefly.constant.BuildStatus;
import firefly.constant.KafkaConfiguration;
import firefly.service.messagecenter.BusinessMessageUUID;
import firefly.service.outbox.OutboxService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class PipelineRetryMessagePublisher {

    @Autowired
    private OutboxService outboxService;

    /*
     * 这里必须用 BEFORE_COMMIT：OutboxService 使用 MANDATORY，必须加入
     * retryPipeline 已有的事务。AFTER_COMMIT 就太晚了——那时事务已经关闭，
     * Outbox 插入无法再与重试的状态变更保持原子性。
     */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void publish(PipelineRetryPreparedEvent event) {
        TriggerStageMessage message = new TriggerStageMessage();
        message.setStageBuildID(event.stageBuildID())
            .setBuildStatus(BuildStatus.RUNNING)
            .setExecutionAttempt(event.executionAttempt())
            .setMessageUUID(
                BusinessMessageUUID.stage(
                    event.stageBuildID(),
                    event.executionAttempt(),
                    BuildStatus.RUNNING));
        outboxService.enqueue(KafkaConfiguration.STAGE_TOPIC, message);
    }
}
