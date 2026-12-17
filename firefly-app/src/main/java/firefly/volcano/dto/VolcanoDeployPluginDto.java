package firefly.volcano.dto;

import firefly.bean.dto.AbstractPluginDto;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 部署 Job 的配置，查询流水线时作为 pluginRaw 返回。runAs 和 timeoutSeconds 是补上默认值之后的值。
 *
 * <p>查询流水线的代码用一个没有注册任何模块的 ObjectMapper 序列化它，所以这里不能有 java.time
 * 类型的字段。
 */
@EqualsAndHashCode(callSuper = true)
@ToString
@Data
@Accessors(chain = true)
public class VolcanoDeployPluginDto extends AbstractPluginDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 4471902356618842257L;

    private Long jobConfigID;
    private String instanceId;
    private String appName;
    private String deployScript;
    private String runAs;
    private Integer timeoutSeconds;
}
