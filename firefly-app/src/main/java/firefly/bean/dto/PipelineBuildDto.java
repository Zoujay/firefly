package firefly.bean.dto;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.constant.BuildStatus;
import firefly.constant.TriggerOrigin;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Accessors(chain = true)
public class PipelineBuildDto {

    private TriggerOrigin triggerOrigin;
    private Long TriggerOriginID;
    private Long pipelineID;
    private String pipelineUUID;
    private BuildStatus buildStatus;
    private Integer executionAttempt = 0;

    /** 手动执行请求里的 triggerInput，含义由触发源自己解释；其他触发方式下为 null。 */
    private JsonNode triggerInput;

    /**
     * 触发源在建单事务开始之前取回的信息（见 ITriggerOrigin#prepareTrigger），由同一个触发源在
     * buildMessage() 里使用。它只在这一次请求里传递，不落库，也不进入 Kafka。
     */
    private Object triggerContext;
}
