package firefly.artifact.support;

import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 调用制品库服务之前的检查：线程上不能有数据库事务，也不能占着池化连接。
 *
 * <p>制品库服务是另一个进程，调用它是一次远程调用。放进事务里的话，事务会一直占着数据库连接等
 * 对方响应。一旦以后回归成"事务包住远程调用"，这里会立即报错，而不是让连接池慢慢被耗尽。做法
 * 与 PluginExecutor 里的检查相同。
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
