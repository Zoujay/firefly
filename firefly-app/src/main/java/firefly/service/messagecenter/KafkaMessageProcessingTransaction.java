package firefly.service.messagecenter;

import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.bean.dto.message.TriggerJobMessage;
import firefly.bean.dto.message.TriggerPipelineMessage;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.bean.dto.message.TriggerStageMessage;
import firefly.constant.BuildStatus;
import firefly.constant.MessageCategory;
import firefly.constant.MessageProcessingStatus;
import firefly.model.message.KafkaMessage;
import firefly.service.pluginbuild.PluginExecution;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 在短 MySQL 事务中执行已归档的 Inbox 消息。
 *
 * <p>对大多数消息来说，一个事务就完成全部工作：业务状态、每一条下游 Outbox 插入，以及 Inbox 的
 * PROCESSING -> SUCCESS 状态转换一起提交。任何异常都会把它们全部回滚；随后协调器在另一个事务中
 * 记录 FAILURE。
 *
 * <p>Job RUNNING 消息还要运行 Plugin，可能耗时数分钟。如果在这里运行，整个运行期间都会占着一个
 * 池化连接和 Job 行锁，因此把工作拆开：
 *
 * <ol>
 *   <li>{@link #process} 把 Job 和 Plugin 构建标记为 RUNNING 并提交，Inbox 消息保持
 *       PROCESSING。它返回待执行的 Plugin 运行。
 *   <li>协调器在没有打开任何事务的情况下运行 Plugin。
 *   <li>{@link #completePluginExecution} 在同一个事务中把 Plugin 结果写入 Outbox，并把 Inbox
 *       消息标记为 SUCCESS。
 * </ol>
 *
 * <p>如果进程在第 1 步和第 3 步之间停止，消息会停在 PROCESSING，需要通过现有的 reset-processing
 * 和 retry 接口恢复；重试时会再次运行 Plugin。
 */
@Service
public class KafkaMessageProcessingTransaction {

    @Autowired
    private KafkaMessageStateService stateService;

    @Autowired
    private MessageCenter messageCenter;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 处理一条消息。
     *
     * @return 消息启动了一个 Job 时，返回本事务提交后要执行的 Plugin 运行；此时 Inbox 消息仍是
     *     PROCESSING，必须通过 {@link #completePluginExecution} 完成。消息已完全处理并标记为
     *     SUCCESS 时返回空。
     */
    @Transactional(rollbackFor = Exception.class)
    public Optional<PluginExecution> process(
        MessageCategory category, String messageUUID, String processorID) throws Exception {
        KafkaMessage archivedMessage = requireOwned(category, messageUUID, processorID);

        Optional<PluginExecution> pluginExecution =
            dispatch(category, archivedMessage.getPayload());
        if (pluginExecution.isPresent()) {
            return pluginExecution;
        }

        markSuccess(category, messageUUID, processorID);
        return Optional.empty();
    }

    /**
     * 记录由 {@link #process} 启动的 Plugin 运行的结果，并完成对应的 Inbox 消息。
     *
     * <p>如果消息已不再是由当前 processor 持有的 PROCESSING 状态，就会失败，例如管理员在 Plugin
     * 运行期间重置了它。此时运行结果会被丢弃，管理员发起的重试会再次运行 Plugin。
     */
    @Transactional(rollbackFor = Exception.class)
    public void completePluginExecution(
        MessageCategory category,
        String messageUUID,
        String processorID,
        PluginExecution execution,
        BuildStatus result) {
        requireOwned(category, messageUUID, processorID);
        messageCenter.onPluginExecuted(execution, result);
        markSuccess(category, messageUUID, processorID);
    }

    private KafkaMessage requireOwned(
        MessageCategory category, String messageUUID, String processorID) {
        KafkaMessage archivedMessage = stateService.getRequired(category, messageUUID);
        if (archivedMessage.getProcessingStatus() != MessageProcessingStatus.PROCESSING
            || !StringUtils.equals(archivedMessage.getProcessorID(), processorID)) {
            throw new IllegalStateException(
                "Kafka message is not owned by this processor: " + messageUUID);
        }
        return archivedMessage;
    }

    private void markSuccess(MessageCategory category, String messageUUID, String processorID) {
        if (!stateService.markSuccess(category, messageUUID, processorID)) {
            throw new IllegalStateException(
                "Failed to transition Inbox message to SUCCESS: " + messageUUID);
        }
    }

    private Optional<PluginExecution> dispatch(MessageCategory category, String payload)
        throws Exception {
        switch (category) {
            case PIPELINE -> messageCenter.onPipelineMessage(
                objectMapper.readValue(payload, TriggerPipelineMessage.class));
            case STAGE -> messageCenter.onStageMessage(
                objectMapper.readValue(payload, TriggerStageMessage.class));
            case JOB -> {
                TriggerJobMessage jobMessage =
                    objectMapper.readValue(payload, TriggerJobMessage.class);
                if (jobMessage.getBuildStatus() != BuildStatus.SUCCESS
                    && jobMessage.getBuildStatus() != BuildStatus.FAILURE) {
                    return Optional.of(messageCenter.startJob(jobMessage));
                }
                messageCenter.onJobMessage(jobMessage);
            }
            case PLUGIN -> messageCenter.onPluginMessage(
                objectMapper.readValue(payload, TriggerPluginMessage.class));
        }
        return Optional.empty();
    }
}
