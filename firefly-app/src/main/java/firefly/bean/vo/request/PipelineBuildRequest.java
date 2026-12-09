package firefly.bean.vo.request;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serial;
import java.io.Serializable;

@Data
@AllArgsConstructor
@NoArgsConstructor
@ToString
public class PipelineBuildRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 6657589502599019811L;
    @NotNull
    private Long pipelineId;

    @NotNull
    @Size(min = 64, max = 64)
    private String uuid;

    @NotNull
    private TriggerModel triggerModel;
    @NotNull
    private TriggerMatch triggerMatch;

    @NotNull
    private TriggerOrigin triggerOrigin;

    /**
     * 本次触发的输入，含义由触发源自己解释，与创建时的 originInfo 对应。ARTIFACT 触发源用它提交
     * 所选的制品，是必填的；其他触发源不使用它。
     */
    private JsonNode triggerInput;
}
