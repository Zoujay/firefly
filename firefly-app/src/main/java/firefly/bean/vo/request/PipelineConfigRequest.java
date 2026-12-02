package firefly.bean.vo.request;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.constant.TriggerMatch;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
@ToString
public class PipelineConfigRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 6657589502599019811L;

    @NotNull
    @Size(min = 64, max = 64)
    private String uuid;

    @NotNull
    @Size(min = 10, max = 64)
    private String name;

    @NotNull
    private TriggerModel triggerModel;
    @NotNull
    private TriggerMatch triggerMatch;
    @NotNull
    private TriggerOrigin triggerOrigin;

    @Size(max = 512)
    private String branchPattern;

    @NotNull
    private JsonNode originInfo;
    // 至少要有一个 Stage。没有 Stage 的 Pipeline 触发后找不到可运行的 Stage，
    // 构建会一直停在未完成的状态，所以在创建时就拒绝。
    @NotEmpty
    @Valid
    private List<StageConfigRequest> stageConfigs;
}
