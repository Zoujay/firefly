package firefly.service.messagecenter;

import firefly.constant.BuildStatus;
import firefly.constant.MessageCategory;
import firefly.service.pluginbuild.PluginExecution;
import firefly.service.pluginbuild.PluginExecutor;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * 协调自动触发和管理员触发的 Inbox 处理。
 *
 * <p>这里有意不设 Inbox 轮询器。新记录在 ACK 之后由监听器处理一次。因崩溃或异常遗留下来的
 * ARCHIVED、PROCESSING 或 FAILURE 记录会持久保留，只能通过人工恢复 API 继续处理。
 *
 * <p>本类不是事务性的，也不能在事务内部调用：它在两个短事务之间运行 Plugin，此时调用线程不持有
 * 任何池化连接。
 */
@Slf4j
@Service
public class KafkaMessageProcessingCoordinator {

    @Autowired
    private KafkaMessageStateService stateService;

    @Autowired
    private KafkaMessageProcessingTransaction processingTransaction;

    @Autowired
    private PluginExecutor pluginExecutor;

    public boolean process(MessageCategory category, String messageUUID) {
        String processorID = UUID.randomUUID().toString();
        if (!stateService.claim(category, messageUUID, processorID)) {
            return false;
        }

        try {
            Optional<PluginExecution> pluginExecution =
                processingTransaction.process(category, messageUUID, processorID);
            if (pluginExecution.isPresent()) {
                // Job RUNNING 事务已经提交：Plugin 运行期间，它的连接已回到连接池，
                // Job 行也没有被锁住。
                BuildStatus result = pluginExecutor.execute(pluginExecution.get());
                processingTransaction.completePluginExecution(
                    category, messageUUID, processorID, pluginExecution.get(), result);
            }
            return true;
        } catch (Exception exception) {
            boolean marked =
                stateService.markFailure(category, messageUUID, processorID, exception);
            if (!marked) {
                log.error(
                    "Failed to record Inbox processing failure: category={}, messageUUID={},"
                        + " processorID={}",
                    category,
                    messageUUID,
                    processorID,
                    exception);
            } else {
                log.error(
                    "Inbox processing failed and requires manual recovery: category={},"
                        + " messageUUID={}",
                    category,
                    messageUUID,
                    exception);
            }
            return false;
        }
    }
}
