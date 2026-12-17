package firefly.service.pluginconfig;

import firefly.bean.vo.request.JobConfigRequest;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.bean.vo.request.StageConfigRequest;
import firefly.constant.PluginType;

import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 创建流水线的事务开始之前，让每个 Job 的 Plugin 校验自己的配置。
 *
 * <p>道理与 TriggerOriginPreparer 相同：校验里可能有远程调用，不能放进 createPipeline() 的事务。
 * 这个类有意不加 {@code @Transactional}，它的调用方（Controller）也没有事务。
 */
@Component
public class PluginConfigPreparer {

    private final Map<PluginType, IPluginConfig> pluginConfigs;

    public PluginConfigPreparer(List<IPluginConfig> pluginConfigs) {
        Map<PluginType, IPluginConfig> map = new EnumMap<>(PluginType.class);
        for (IPluginConfig pluginConfig : pluginConfigs) {
            map.put(pluginConfig.getPluginType(), pluginConfig);
        }
        this.pluginConfigs = map;
    }

    public void validateBeforeCreate(PipelineConfigRequest request) {
        for (StageConfigRequest stage : request.getStageConfigs()) {
            for (List<JobConfigRequest> jobChain : stage.getJobConfigs()) {
                for (JobConfigRequest job : jobChain) {
                    // 请求的校验到不了 Job 这一层，所以这里可能遇到空值。它们不归 Plugin 管，
                    // 跳过之后由创建事务拒绝。
                    if (job != null && job.getPluginType() != null) {
                        pluginConfig(job.getPluginType())
                            .validateBeforeCreate(job.getPluginRaw(), request);
                    }
                }
            }
        }
    }

    private IPluginConfig pluginConfig(PluginType pluginType) {
        IPluginConfig pluginConfig = pluginConfigs.get(pluginType);
        if (pluginConfig == null) {
            throw new IllegalStateException("Unsupported plugin type: " + pluginType);
        }
        return pluginConfig;
    }
}
