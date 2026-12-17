package firefly.volcano.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import firefly.bean.dto.JobBuildContext;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.service.messagecenter.BusinessMessageUUID;
import firefly.volcano.dao.VolcanoDeployBuildDao;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.support.MutableClock;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

class VolcanoDeployPluginBuildTests {

    private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-17T08:10:00.123456");

    private final VolcanoDeployBuildDao buildDao = mock(VolcanoDeployBuildDao.class);
    private final VolcanoDeployPluginBuild pluginBuild =
        new VolcanoDeployPluginBuild(
            buildDao, new MutableClock(Instant.parse("2026-12-17T08:10:00.123456789Z")));

    @BeforeEach
    void assignIds() {
        when(buildDao.save(any()))
            .thenAnswer(
                invocation -> invocation.<VolcanoDeployBuildEntity>getArgument(0).setId(13L));
    }

    @Test
    void savesAPendingRecord() {
        JobBuildContext context = new JobBuildContext();
        context
            .setPluginID(7L)
            .setJobBuildID(22L)
            .setPipelineBuildID(5001L)
            .setExecutionAttempt(0);

        assertEquals(PluginType.VOLCANO_DEPLOY, pluginBuild.getPluginType());
        assertEquals(13L, pluginBuild.savePluginBuild(context));

        assertEquals(newRecord(0), saved());
    }

    /** 每次尝试一条新的记录，旧的不动。 */
    @ParameterizedTest
    @EnumSource(value = DeployPhase.class, names = {"PENDING", "FINISHED"})
    void insertsANewRecordForARetry(DeployPhase phase) {
        VolcanoDeployBuildEntity previous = previous(phase);
        VolcanoDeployBuildEntity unchanged = previous(phase);
        when(buildDao.findFirstByJobBuildIdOrderByExecutionAttemptDesc(22L))
            .thenReturn(Optional.of(previous));

        pluginBuild.prepareRetry(22L, 1);

        assertEquals(newRecord(1), saved());
        assertEquals(unchanged, previous);
    }

    /** 命令可能还在目标机上执行。 */
    @ParameterizedTest
    @EnumSource(value = DeployPhase.class, names = {"DISPATCHING", "INVOKED"})
    void refusesToRetryAnUnfinishedDeployment(DeployPhase phase) {
        when(buildDao.findFirstByJobBuildIdOrderByExecutionAttemptDesc(22L))
            .thenReturn(Optional.of(previous(phase)));

        IllegalStateException exception =
            assertThrows(
                IllegalStateException.class, () -> pluginBuild.prepareRetry(22L, 1));

        assertEquals(
            "The previous deployment is not finished: deployBuildId=12, phase=" + phase,
            exception.getMessage());
        verify(buildDao, never()).save(any());
    }

    @Test
    void refusesToRetryWithoutARecord() {
        when(buildDao.findFirstByJobBuildIdOrderByExecutionAttemptDesc(22L))
            .thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> pluginBuild.prepareRetry(22L, 1));
        assertNull(pluginBuild.getPluginBuildIDByJobBuildID(22L));
    }

    @Test
    void startsOnlyTheMatchingAttempt() {
        when(buildDao.markRunning(12L, 0)).thenReturn(1);

        pluginBuild.startPluginBuild(12L, 0);

        assertThrows(IllegalStateException.class, () -> pluginBuild.startPluginBuild(12L, 1));
    }

    @Test
    void updatesTheStatusOnlyWithTheRecordedResult() {
        when(buildDao.updateTerminalStatus(12L, 0, BuildStatus.SUCCESS, "SUCCESS")).thenReturn(1);

        assertTrue(pluginBuild.updatePluginBuild(12L, BuildStatus.SUCCESS, 0));
        assertFalse(pluginBuild.updatePluginBuild(12L, BuildStatus.FAILURE, 0));
    }

    @ParameterizedTest
    @EnumSource(value = BuildStatus.class, names = {"SUCCESS", "FAILURE"})
    void reportsTheRecordedResult(BuildStatus result) {
        when(buildDao.findById(12L))
            .thenReturn(
                Optional.of(previous(DeployPhase.FINISHED).setResult(result.name())));

        TriggerPluginMessage message = pluginBuild.triggerPluginBuild(12L, result, 0);

        assertEquals(PluginType.VOLCANO_DEPLOY, message.getPluginType());
        assertEquals(12L, message.getPluginBuildID());
        assertEquals(0, message.getExecutionAttempt());
        assertEquals(result, message.getStatus());
        assertEquals(
            BusinessMessageUUID.plugin(PluginType.VOLCANO_DEPLOY, 12L, 0, result),
            message.getMessageUUID());
        assertEquals(22L, pluginBuild.getJobBuildID(12L));
    }

    /** Runner 抛出异常时，框架会把结果当成 FAILURE；记录还没有结论，或者结论不同，都不接受。 */
    @Test
    void refusesAResultThatIsNotRecorded() {
        for (DeployPhase phase : DeployPhase.values()) {
            String recorded = phase == DeployPhase.FINISHED ? "SUCCESS" : "";
            when(buildDao.findById(12L))
                .thenReturn(Optional.of(previous(phase).setResult(recorded)));

            IllegalStateException exception =
                assertThrows(
                    IllegalStateException.class,
                    () -> pluginBuild.triggerPluginBuild(12L, BuildStatus.FAILURE, 0));

            assertTrue(
                exception
                    .getMessage()
                    .startsWith(
                        "The deployment did not conclude with FAILURE: deployBuildId=12, phase="
                            + phase + ", result='" + recorded + "'"),
                exception.getMessage());
        }
    }

    private VolcanoDeployBuildEntity saved() {
        ArgumentCaptor<VolcanoDeployBuildEntity> saved =
            ArgumentCaptor.forClass(VolcanoDeployBuildEntity.class);
        verify(buildDao).save(saved.capture());
        return saved.getValue();
    }

    private static VolcanoDeployBuildEntity newRecord(int executionAttempt) {
        return new VolcanoDeployBuildEntity()
            .setId(13L)
            .setPluginId(7L)
            .setJobBuildId(22L)
            .setPipelineBuildId(5001L)
            .setStatus(BuildStatus.PENDING)
            .setPhase(DeployPhase.PENDING)
            .setExecutionAttempt(executionAttempt)
            .setCreatedAt(NOW);
    }

    private static VolcanoDeployBuildEntity previous(DeployPhase phase) {
        return new VolcanoDeployBuildEntity()
            .setId(12L)
            .setPluginId(7L)
            .setJobBuildId(22L)
            .setPipelineBuildId(5001L)
            .setStatus(BuildStatus.FAILURE)
            .setPhase(phase)
            .setExecutionAttempt(0)
            .setInvocationName("firefly-previous")
            .setInvocationId("ivk-previous")
            .setErrorCode("VOLCANO_DEPLOY_SCRIPT_FAILED");
    }
}
