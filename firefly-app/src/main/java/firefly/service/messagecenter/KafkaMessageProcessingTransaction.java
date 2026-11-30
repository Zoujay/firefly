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
 * Executes archived Inbox messages in short MySQL transactions.
 *
 * <p>For most messages one transaction does everything: the business state, every downstream
 * Outbox insert, and the Inbox PROCESSING -> SUCCESS transition commit together. Any exception
 * rolls all of them back; the coordinator then records FAILURE in a separate transaction.
 *
 * <p>A Job RUNNING message also runs a plugin, which may take minutes. Running it here would keep a
 * pooled connection and the Job row lock for the whole run, so the work is split:
 *
 * <ol>
 *   <li>{@link #process} marks the Job and plugin build RUNNING and commits, leaving the Inbox
 *       message PROCESSING. It returns the plugin run to perform.
 *   <li>The coordinator runs the plugin with no transaction open.
 *   <li>{@link #completePluginExecution} writes the plugin result to the Outbox and marks the Inbox
 *       message SUCCESS in one transaction.
 * </ol>
 *
 * <p>If the process stops between steps 1 and 3, the message stays PROCESSING and is recovered
 * through the existing reset-processing and retry endpoints; the retry runs the plugin again.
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
     * Processes one message.
     *
     * @return the plugin run to perform after this transaction commits, when the message started a
     *     Job. The Inbox message is then still PROCESSING and must be finished with {@link
     *     #completePluginExecution}. Empty when the message is fully processed and marked SUCCESS.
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
     * Records the result of a plugin run started by {@link #process} and finishes its Inbox message.
     *
     * <p>Fails if the message is no longer PROCESSING under this processor, for example because an
     * operator reset it while the plugin was running. The result is then discarded, and the
     * operator's retry runs the plugin again.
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
