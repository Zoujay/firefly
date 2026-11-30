package firefly.service.messagecenter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import firefly.constant.BuildStatus;
import firefly.constant.MessageCategory;
import firefly.constant.PluginType;
import firefly.service.pluginbuild.PluginExecution;
import firefly.service.pluginbuild.PluginExecutor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class KafkaMessageProcessingCoordinatorTests {

    private static final PluginExecution EXECUTION =
        new PluginExecution(PluginType.TEXT, 70L, 50L, 0);

    @Mock
    private KafkaMessageStateService stateService;

    @Mock
    private KafkaMessageProcessingTransaction processingTransaction;

    @Mock
    private PluginExecutor pluginExecutor;

    @InjectMocks
    private KafkaMessageProcessingCoordinator coordinator;

    @Test
    void runsThePluginBetweenTheStartAndCompletionTransactions() throws Exception {
        when(stateService.claim(eq(MessageCategory.JOB), eq("job-running"), anyString()))
            .thenReturn(true);
        when(processingTransaction.process(eq(MessageCategory.JOB), eq("job-running"), anyString()))
            .thenReturn(Optional.of(EXECUTION));
        when(pluginExecutor.execute(EXECUTION)).thenReturn(BuildStatus.SUCCESS);

        assertTrue(coordinator.process(MessageCategory.JOB, "job-running"));

        InOrder order = inOrder(processingTransaction, pluginExecutor);
        order.verify(processingTransaction)
            .process(eq(MessageCategory.JOB), eq("job-running"), anyString());
        order.verify(pluginExecutor).execute(EXECUTION);
        order.verify(processingTransaction)
            .completePluginExecution(
                eq(MessageCategory.JOB),
                eq("job-running"),
                anyString(),
                eq(EXECUTION),
                eq(BuildStatus.SUCCESS));
        verify(stateService, never()).markFailure(any(), any(), any(), any());
    }

    @Test
    void doesNotRunAPluginForOtherMessages() throws Exception {
        when(stateService.claim(eq(MessageCategory.STAGE), eq("stage"), anyString()))
            .thenReturn(true);
        when(processingTransaction.process(eq(MessageCategory.STAGE), eq("stage"), anyString()))
            .thenReturn(Optional.empty());

        assertTrue(coordinator.process(MessageCategory.STAGE, "stage"));

        verify(pluginExecutor, never()).execute(any());
        verify(processingTransaction, never())
            .completePluginExecution(any(), any(), any(), any(), any());
    }

    @Test
    void marksTheMessageFailedWhenThePluginResultCannotBeRecorded() throws Exception {
        when(stateService.claim(eq(MessageCategory.JOB), eq("job-running"), anyString()))
            .thenReturn(true);
        when(processingTransaction.process(eq(MessageCategory.JOB), eq("job-running"), anyString()))
            .thenReturn(Optional.of(EXECUTION));
        when(pluginExecutor.execute(EXECUTION)).thenReturn(BuildStatus.SUCCESS);
        IllegalStateException failure = new IllegalStateException("database unavailable");
        doThrow(failure)
            .when(processingTransaction)
            .completePluginExecution(
                eq(MessageCategory.JOB),
                eq("job-running"),
                anyString(),
                eq(EXECUTION),
                eq(BuildStatus.SUCCESS));
        when(stateService.markFailure(
            eq(MessageCategory.JOB), eq("job-running"), anyString(), eq(failure)))
            .thenReturn(true);

        assertFalse(coordinator.process(MessageCategory.JOB, "job-running"));

        verify(stateService)
            .markFailure(eq(MessageCategory.JOB), eq("job-running"), anyString(), eq(failure));
    }
}
