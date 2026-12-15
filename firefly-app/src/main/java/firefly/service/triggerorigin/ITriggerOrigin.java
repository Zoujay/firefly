package firefly.service.triggerorigin;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.bean.dto.BaseTriggerOriginDto;
import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.message.BaseMessage;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.TriggerOrigin;

public interface ITriggerOrigin {

    TriggerOrigin getTriggerOrigin();

    BaseTriggerOriginDto parseTriggerOrigin(JsonNode triggerOrigin);

    BaseMessage buildMessage(PipelineBuildDto pipelineBuildDto, Long pipelineBuildID);

    Long saveTriggerOrigin(JsonNode triggerOrigin, Long pipelineID);

    /**
     * 创建流水线的事务开始之前调用，线程上没有数据库事务。
     *
     * <p>这是给远程调用留的位置：需要问别的服务才能完成的校验放在这里，而不是放进
     * saveTriggerOrigin()，后者在创建流水线的事务里。校验不通过时抛出异常，流水线不会被创建。
     * 默认什么都不做。
     */
    default void validateBeforeCreate(PipelineConfigRequest pipelineConfigRequest) {
    }

    /**
     * 建单事务开始之前调用，线程上没有数据库事务。
     *
     * <p>这是给远程调用留的位置：本次触发需要向别的服务取回的信息在这里取，结果放进
     * pipelineBuildDto 的 triggerContext 带进事务，再由 buildMessage() 使用。失败时抛出异常，
     * 不会留下任何构建记录。默认什么都不做。
     */
    default void prepareTrigger(PipelineBuildDto pipelineBuildDto) {
    }
}
