package firefly.bean.vo.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

@Data
public class StageConfigRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1318158863443930509L;

    @NotNull
    @Size(min = 64, max = 64)
    private String uuid;

    @NotNull
    @Size(min = 10, max = 64)
    private String name;

    // 每个 Stage 至少要有一个 Job：jobConfigs 不能为空，其中每条 Job Chain 也不能为空。
    @NotEmpty
    @Valid
    private List<@NotEmpty List<JobConfigRequest>> jobConfigs;
}
