package firefly.artifact.storage;

/**
 * 对象当前的元数据。
 *
 * @param versionId Bucket 未开启版本控制时为空字符串
 */
public record ObjectMetadata(long sizeBytes, String etag, String versionId) {

}
