package firefly.artifact.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 制品库服务"查询单个制品库"接口的响应里，流水线服务用得到的字段。
 *
 * <p>请求和响应类型两边各自定义，所以这里只声明用到的字段，其余的忽略。
 *
 * @param id 制品库的 public_id
 * @param status 制品库的状态；只有 ACTIVE 的制品库可以被流水线选用
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ArtifactRepositoryInfo(String id, String name, String type, String status) {

    private static final String STATUS_ACTIVE = "ACTIVE";

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }
}
