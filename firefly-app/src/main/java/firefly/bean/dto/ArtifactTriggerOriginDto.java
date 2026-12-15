package firefly.bean.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * 创建流水线时 ARTIFACT 触发源的 originInfo：选定的制品库，以及可选的上传名限定。里面没有任何
 * 凭据。
 */
@EqualsAndHashCode(callSuper = false)
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ArtifactTriggerOriginDto extends BaseTriggerOriginDto {

    /** 制品库的 public_id。 */
    private String repositoryId;

    /** 限定的上传名；空字符串表示不限定。 */
    private String uploadName;
}
