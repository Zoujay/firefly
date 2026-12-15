package firefly.artifact.support;

import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 访问 TOS 之前的检查：线程上不能有数据库事务，也不能占着池化连接。
 *
 * <p>上传一个制品可能要几分钟，HeadBucket、HeadObject 也都是远程调用。一旦以后回归成"事务包住
 * 整个上传"，这里会立即报错，而不是让连接池慢慢被耗尽。做法与流水线服务 PluginExecutor 里的
 * 检查相同。
 */
public final class NoTransaction {

    private NoTransaction() {
    }

    public static void require(String operation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || !TransactionSynchronizationManager.getResourceMap().isEmpty()) {
            throw new IllegalStateException(
                operation + " must run with no transaction or connection bound to the thread");
        }
    }
}
