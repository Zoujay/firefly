package firefly.artifact.storage;

/**
 * 访问存储失败。
 *
 * <p>消息只包含操作名、HTTP 状态码、Provider 错误码和 RequestId，可以直接放进接口的错误
 * 消息里；它不包含凭据、对象 Key 和预签名地址。原始异常保留在 cause 里，只用于写日志。
 */
public class ArtifactStorageException extends RuntimeException {

    public ArtifactStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
