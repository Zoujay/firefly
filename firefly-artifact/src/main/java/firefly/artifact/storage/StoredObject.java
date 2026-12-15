package firefly.artifact.storage;

/**
 * 一次写入的结果。
 *
 * @param etag 存储返回的 ETag，原样保存
 * @param versionId Bucket 未开启版本控制时为空字符串
 */
public record StoredObject(String etag, String versionId) {

}
