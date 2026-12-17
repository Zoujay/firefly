package firefly.service.pluginconfig;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.bean.dto.AbstractPluginDto;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.PluginType;

public interface IPluginConfig {

    PluginType getPluginType();

    /**
     * 创建流水线的事务开始之前，校验一个 Job 的 pluginRaw，可以包含远程调用。校验不通过时抛出
     * 异常，流水线不会被创建。默认什么都不做。
     *
     * <p>由 {@link PluginConfigPreparer} 在事务之外调用，所以实现这个方法时不能让它处在事务里，
     * 也就是不要把 {@code @Transactional} 加在类上。
     *
     * @param pluginRaw 这个 Job 的 pluginRaw，请求里没有时可能是 null
     * @param request 整个创建请求，用来核对与触发源等其他部分的关系
     */
    default void validateBeforeCreate(JsonNode pluginRaw, PipelineConfigRequest request) {
    }

    Long savePlugin(JsonNode pluginRaw, Long jobConfigID);

    AbstractPluginDto getPlugin(Long id);
}
