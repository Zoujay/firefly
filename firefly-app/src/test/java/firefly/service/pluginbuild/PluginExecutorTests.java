package firefly.service.pluginbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import firefly.constant.BuildStatus;
import firefly.constant.PluginType;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

class PluginExecutorTests {

    private static final PluginExecution EXECUTION =
        new PluginExecution(PluginType.TEXT, 70L, 50L, 0);

    @Test
    void returnsTheRunnerResult() {
        PluginExecutor executor = executorWith(execution -> BuildStatus.FAILURE);

        assertEquals(BuildStatus.FAILURE, executor.execute(EXECUTION));
    }

    @Test
    void recordsAThrowingPluginAsFailure() {
        PluginExecutor executor =
            executorWith(
                execution -> {
                    throw new IllegalStateException("deploy failed");
                });

        assertEquals(BuildStatus.FAILURE, executor.execute(EXECUTION));
    }

    @Test
    void recordsANonTerminalResultAsFailure() {
        assertEquals(
            BuildStatus.FAILURE, executorWith(execution -> BuildStatus.RUNNING).execute(EXECUTION));
        assertEquals(BuildStatus.FAILURE, executorWith(execution -> null).execute(EXECUTION));
    }

    @Test
    void rejectsAPluginTypeWithoutARunner() {
        PluginExecutor executor = new PluginExecutor(List.of());

        assertThrows(IllegalStateException.class, () -> executor.execute(EXECUTION));
    }

    @Test
    void rejectsTwoRunnersForOnePluginType() {
        IPluginRunner first = runner(execution -> BuildStatus.SUCCESS);
        IPluginRunner second = runner(execution -> BuildStatus.SUCCESS);

        assertThrows(IllegalStateException.class, () -> new PluginExecutor(List.of(first, second)));
    }

    @Test
    void refusesToRunInsideATransactionScope() {
        AtomicInteger runs = new AtomicInteger();
        PluginExecutor executor =
            executorWith(
                execution -> {
                    runs.incrementAndGet();
                    return BuildStatus.SUCCESS;
                });

        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThrows(IllegalStateException.class, () -> executor.execute(EXECUTION));
        } finally {
            TransactionSynchronizationManager.clear();
        }
        assertEquals(0, runs.get());
    }

    @Test
    void refusesToRunWithAResourceBoundToTheThread() {
        AtomicInteger runs = new AtomicInteger();
        PluginExecutor executor =
            executorWith(
                execution -> {
                    runs.incrementAndGet();
                    return BuildStatus.SUCCESS;
                });
        Object key = new Object();

        TransactionSynchronizationManager.bindResource(key, "connection");
        try {
            assertThrows(IllegalStateException.class, () -> executor.execute(EXECUTION));
        } finally {
            TransactionSynchronizationManager.unbindResource(key);
        }
        assertEquals(0, runs.get());
    }

    private static PluginExecutor executorWith(Function<PluginExecution, BuildStatus> run) {
        return new PluginExecutor(List.of(runner(run)));
    }

    private static IPluginRunner runner(Function<PluginExecution, BuildStatus> run) {
        return new IPluginRunner() {
            @Override
            public PluginType getPluginType() {
                return PluginType.TEXT;
            }

            @Override
            public BuildStatus run(PluginExecution execution) {
                return run.apply(execution);
            }
        };
    }
}
