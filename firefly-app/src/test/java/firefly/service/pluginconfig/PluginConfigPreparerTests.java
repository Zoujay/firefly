package firefly.service.pluginconfig;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;

import firefly.bean.dto.AbstractPluginDto;
import firefly.bean.vo.request.JobConfigRequest;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.bean.vo.request.StageConfigRequest;
import firefly.constant.PluginType;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.Arrays;
import java.util.List;

class PluginConfigPreparerTests {

    private final IPluginConfig text = mock(IPluginConfig.class);
    private final IPluginConfig deploy = mock(IPluginConfig.class);

    @BeforeEach
    void setUp() {
        when(text.getPluginType()).thenReturn(PluginType.TEXT);
        when(deploy.getPluginType()).thenReturn(PluginType.VOLCANO_DEPLOY);
    }

    /** 每个 Stage、每条 Job 链上的每个 Job 都校验，交给它自己的 Plugin。 */
    @Test
    void asksThePluginOfEveryJob() {
        JobConfigRequest first = job(PluginType.TEXT, "first");
        JobConfigRequest second = job(PluginType.VOLCANO_DEPLOY, "second");
        JobConfigRequest third = job(PluginType.TEXT, "third");
        JobConfigRequest fourth = job(PluginType.VOLCANO_DEPLOY, "fourth");
        PipelineConfigRequest request =
            request(stage(List.of(first, second), List.of(third)), stage(List.of(fourth)));

        preparer(text, deploy).validateBeforeCreate(request);

        InOrder inOrder = inOrder(text, deploy);
        inOrder.verify(text).validateBeforeCreate(first.getPluginRaw(), request);
        inOrder.verify(deploy).validateBeforeCreate(second.getPluginRaw(), request);
        inOrder.verify(text).validateBeforeCreate(third.getPluginRaw(), request);
        inOrder.verify(deploy).validateBeforeCreate(fourth.getPluginRaw(), request);
    }

    @Test
    void stopsAtTheFirstRejection() {
        JobConfigRequest rejected = job(PluginType.VOLCANO_DEPLOY, "rejected");
        PipelineConfigRequest request =
            request(stage(List.of(rejected, job(PluginType.TEXT, "not reached"))));
        IllegalArgumentException rejection = new IllegalArgumentException("rejected");
        doThrow(rejection).when(deploy).validateBeforeCreate(rejected.getPluginRaw(), request);

        assertEquals(
            rejection,
            assertThrows(
                IllegalArgumentException.class,
                () -> preparer(text, deploy).validateBeforeCreate(request)));
        verify(text, never()).validateBeforeCreate(any(), any());
    }

    /** 不完整的 Job 由创建流水线的事务拒绝，行为与没有这一步时相同。 */
    @Test
    void skipsIncompleteJobs() {
        PipelineConfigRequest request = request(stage(Arrays.asList(null, job(null, "no type"))));

        assertDoesNotThrow(() -> preparer(text, deploy).validateBeforeCreate(request));
    }

    @Test
    void rejectsAPluginWithoutAnImplementation() {
        PipelineConfigRequest request =
            request(stage(List.of(job(PluginType.VOLCANO_DEPLOY, "unsupported"))));

        IllegalStateException exception =
            assertThrows(
                IllegalStateException.class, () -> preparer(text).validateBeforeCreate(request));

        assertEquals("Unsupported plugin type: VOLCANO_DEPLOY", exception.getMessage());
    }

    /** 没有实现这个方法的 Plugin 不做任何校验。 */
    @Test
    void acceptsEverythingByDefault() {
        IPluginConfig minimal =
            new IPluginConfig() {
                @Override
                public PluginType getPluginType() {
                    return PluginType.TEXT;
                }

                @Override
                public Long savePlugin(JsonNode pluginRaw, Long jobConfigID) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public AbstractPluginDto getPlugin(Long id) {
                    throw new UnsupportedOperationException();
                }
            };

        assertDoesNotThrow(
            () ->
                preparer(minimal)
                    .validateBeforeCreate(request(stage(List.of(job(PluginType.TEXT, "any"))))));
    }

    private static PluginConfigPreparer preparer(IPluginConfig... pluginConfigs) {
        return new PluginConfigPreparer(List.of(pluginConfigs));
    }

    private static PipelineConfigRequest request(StageConfigRequest... stages) {
        PipelineConfigRequest request = new PipelineConfigRequest();
        request.setStageConfigs(List.of(stages));
        return request;
    }

    @SafeVarargs
    private static StageConfigRequest stage(List<JobConfigRequest>... jobChains) {
        StageConfigRequest stage = new StageConfigRequest();
        stage.setJobConfigs(List.of(jobChains));
        return stage;
    }

    private static JobConfigRequest job(PluginType pluginType, String pluginRaw) {
        JobConfigRequest job = new JobConfigRequest();
        job.setPluginType(pluginType);
        job.setPluginRaw(TextNode.valueOf(pluginRaw));
        return job;
    }
}
