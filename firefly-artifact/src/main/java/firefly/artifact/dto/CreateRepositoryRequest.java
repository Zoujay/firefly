package firefly.artifact.dto;

/**
 * 新建制品库的请求。
 *
 * <p>type 用字符串接收而不是枚举：这样类型未知时返回的是 ARTIFACT_REPOSITORY_INVALID，而不是
 * 一个没有错误码的反序列化错误。请求里没有凭据、Region 和前缀。
 */
public record CreateRepositoryRequest(String name, String type, String description, String bucket) {

}
