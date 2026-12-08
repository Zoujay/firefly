package firefly.artifact.storage;

import java.io.InputStream;
import java.time.Duration;
import java.util.Optional;

/**
 * 制品库对存储的全部要求：检查 Bucket、写入、查询元数据、生成预签名 GET。
 *
 * <p>每个方法都是一次远程调用，调用方必须在数据库事务之外调用。调用失败时抛出
 * {@link ArtifactStorageException}，它的消息已经脱敏，不含凭据。
 */
public interface ArtifactStorage {

    /** 检查 Bucket 是否存在、是否在配置的 Region 里。检查本身失败时抛出异常。 */
    BucketCheckResult checkBucket(String bucket);

    /**
     * 把 content 里的 contentLength 个字节写到 bucket 下的 key 上，已有对象会被替换。
     *
     * <p>content 只会被顺序读取一次；实现不负责关闭它。返回值里的 ETag 和 VersionId 取自这一次
     * 写入的响应，而不是事后再查询得到的。
     */
    StoredObject putObject(String bucket, String key, InputStream content, long contentLength);

    /**
     * 查询对象的元数据；对象不存在时返回空。
     *
     * @param versionId 为空时查询当前版本
     */
    Optional<ObjectMetadata> headObject(String bucket, String key, String versionId);

    /**
     * 生成只允许 GET 这一个对象的预签名地址。
     *
     * <p>versionId 不为空时地址绑定这个版本；否则 ifMatchEtag 不为空时，下载请求必须带上
     * {@code If-Match} 请求头，它会出现在返回值的 headers 里。
     */
    PresignedDownload presignGet(
        String bucket, String key, String versionId, String ifMatchEtag, Duration ttl);
}
