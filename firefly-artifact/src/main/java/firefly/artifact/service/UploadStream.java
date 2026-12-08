package firefly.artifact.service;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 转存时读取请求体用的流：边读边计算 SHA-256 并计数，而且正好只读声明的那么多个字节。
 *
 * <ul>
 *   <li>请求体提前结束或读取失败时，记下这件事并抛出 IOException。转存失败之后，调用方据此区分
 *       "请求体不完整"和"存储失败"，不必去猜存储把异常包成了什么样子。
 *   <li>读满声明的长度之后返回 EOF，不会多读。
 *   <li>不支持 mark/reset：每个字节只经过这里一次，校验值不会因为下游重读而算错。
 *   <li>close() 不关闭底下的流，请求体的流归 Servlet 容器管。
 * </ul>
 */
public final class UploadStream extends InputStream {

    private final InputStream source;
    private final long expectedLength;
    private final MessageDigest digest;
    private long count;
    private boolean sourceFailed;

    public UploadStream(InputStream source, long expectedLength) {
        this.source = source;
        this.expectedLength = expectedLength;
        try {
            this.digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        int read = read(single, 0, 1);
        return read < 0 ? -1 : single[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        long remaining = expectedLength - count;
        if (remaining <= 0) {
            return -1;
        }
        int read;
        try {
            read = source.read(buffer, offset, (int) Math.min(length, remaining));
        } catch (IOException exception) {
            sourceFailed = true;
            throw exception;
        }
        if (read < 0) {
            sourceFailed = true;
            throw new EOFException(
                "Request body ended after " + count + " of " + expectedLength + " bytes");
        }
        digest.update(buffer, offset, read);
        count += read;
        return read;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public void close() {
        // 有意不关闭底下的流。
    }

    /** 已经读出的字节数。 */
    public long count() {
        return count;
    }

    /** 是否已经读满声明的长度。 */
    public boolean isComplete() {
        return count == expectedLength;
    }

    /** 请求体是否提前结束或读取失败。 */
    public boolean sourceFailed() {
        return sourceFailed;
    }

    /** 已读内容的 SHA-256，64 位小写十六进制。只在读取结束之后调用一次。 */
    public String sha256Hex() {
        return HexFormat.of().formatHex(digest.digest());
    }
}
