package firefly.service.messagecenter;

import static firefly.constant.PersistenceDefaults.UNSET_TIME;

import firefly.bean.vo.response.KafkaMessageProcessingResponse;
import firefly.constant.MessageCategory;
import firefly.constant.MessageProcessingStatus;
import firefly.dao.message.IJobMessageDao;
import firefly.dao.message.IKafkaMessageDao;
import firefly.dao.message.IPipelineMessageDao;
import firefly.dao.message.IPluginMessageDao;
import firefly.dao.message.IStageMessageDao;
import firefly.model.message.KafkaMessage;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class KafkaMessageStateService {

    @Autowired
    private IPipelineMessageDao pipelineMessageDao;

    @Autowired
    private IStageMessageDao stageMessageDao;

    @Autowired
    private IJobMessageDao jobMessageDao;

    @Autowired
    private IPluginMessageDao pluginMessageDao;

    /**
     * 原子地把 ARCHIVED 或 FAILURE 改为 PROCESSING。
     *
     * <p>领取在业务处理开始之前就提交，这样应用崩溃后，消息仍以 PROCESSING 状态可见。由于这是一次
     * 带条件的数据库更新，针对同一个 UUID 的并发自动或手动尝试，不可能都执行到业务处理逻辑。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claim(MessageCategory category, String messageUUID, String processorID) {
        int updated =
            dao(category)
                .claimForProcessing(
                    messageUUID,
                    List.of(
                        MessageProcessingStatus.ARCHIVED,
                        MessageProcessingStatus.FAILURE),
                    MessageProcessingStatus.PROCESSING,
                    processorID,
                    LocalDateTime.now(),
                    UNSET_TIME,
                    StringUtils.EMPTY);
        return updated == 1;
    }

    /**
     * 加入业务事务，并记录 PROCESSING -> SUCCESS。
     *
     * <p>这里有意使用 MANDATORY：成功标记绝不能在独立的事务中提交，它必须与
     * Pipeline/Stage/Job/Plugin 的变更以及下游 Outbox 插入一起提交或一起回滚。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markSuccess(MessageCategory category, String messageUUID, String processorID) {
        int updated =
            dao(category)
                .markProcessingSuccess(
                    messageUUID,
                    MessageProcessingStatus.PROCESSING,
                    MessageProcessingStatus.SUCCESS,
                    processorID,
                    LocalDateTime.now(),
                    StringUtils.EMPTY);
        return updated == 1;
    }

    /**
     * 在业务事务回滚之后记录 PROCESSING -> FAILURE。必须使用新事务，失败的证据才能保留下来。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markFailure(
        MessageCategory category, String messageUUID, String processorID, Exception exception) {
        String error =
            StringUtils.defaultIfBlank(exception.getMessage(), exception.getClass().getName());
        error = StringUtils.left(error, 2048);
        int updated =
            dao(category)
                .markProcessingFailure(
                    messageUUID,
                    MessageProcessingStatus.PROCESSING,
                    MessageProcessingStatus.FAILURE,
                    processorID,
                    LocalDateTime.now(),
                    error);
        return updated == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean resetProcessing(
        MessageCategory category,
        String messageUUID,
        String expectedProcessorID,
        String reason) {
        String error = StringUtils.left(StringUtils.defaultIfBlank(reason, "MANUAL_RESET"), 2048);
        int updated =
            dao(category)
                .markProcessingFailure(
                    messageUUID,
                    MessageProcessingStatus.PROCESSING,
                    MessageProcessingStatus.FAILURE,
                    expectedProcessorID,
                    LocalDateTime.now(),
                    error);
        return updated == 1;
    }

    @Transactional(readOnly = true)
    public KafkaMessage getRequired(MessageCategory category, String messageUUID) {
        return dao(category)
            .findByMessageUUID(messageUUID)
            .orElseThrow(() -> new KafkaMessageNotFoundException(category, messageUUID));
    }

    @Transactional(readOnly = true)
    public KafkaMessageProcessingResponse getResponse(
        MessageCategory category, String messageUUID) {
        return KafkaMessageProcessingResponse.from(category, getRequired(category, messageUUID));
    }

    @Transactional(readOnly = true)
    public Page<KafkaMessageProcessingResponse> getResponses(
        MessageCategory category, MessageProcessingStatus status, Pageable pageable) {
        return dao(category)
            .findByProcessingStatusOrderByReceivedAtAsc(status, pageable)
            .map(message -> KafkaMessageProcessingResponse.from(category, message));
    }

    private IKafkaMessageDao<? extends KafkaMessage> dao(MessageCategory category) {
        return switch (category) {
            case PIPELINE -> pipelineMessageDao;
            case STAGE -> stageMessageDao;
            case JOB -> jobMessageDao;
            case PLUGIN -> pluginMessageDao;
        };
    }
}
