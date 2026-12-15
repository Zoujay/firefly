package firefly.artifact.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 制品库的引用、名称和类型。
 *
 * @param id 制品库的 public_id，也就是流水线触发源配置里保存的 repositoryId
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ArtifactRepositoryRef(String id, String name, String type) {

}
