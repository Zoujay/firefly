package firefly.volcano.bootstrap;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * 命令输出和火山返回的消息，在保存之前要做的处理：解码、脱敏、截断。
 *
 * <p>脱敏只看文本本身，把所有 http 和 https 地址的查询串换掉，不依赖调用方是否还记得预签名地址，
 * 所以恢复执行时同样有效。
 */
public final class OutputSanitizer {

    public static final String REDACTED = "<redacted>";

    /** 命令输出最多保存多少字节（UTF-8）。 */
    static final int MAX_OUTPUT_BYTES = 16 * 1024;

    static final int MAX_MESSAGE_LENGTH = 1024;

    static final String UNDECODABLE = "firefly: the command output is not valid Base64";

    private static final Pattern URL_QUERY =
        Pattern.compile("(https?://[^\\s?\"'<>]*)\\?[^\\s\"'<>]*", Pattern.CASE_INSENSITIVE);

    private OutputSanitizer() {
    }

    /**
     * 云助手返回的命令输出变成可以保存的文本：按 UTF-8 解码，不合法的字节用替换字符代替；脱敏；
     * 太长时只保留末尾的一段。
     */
    public static String sanitizeOutput(String base64Output) {
        if (base64Output == null || base64Output.isEmpty()) {
            return "";
        }
        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(base64Output);
        } catch (IllegalArgumentException exception) {
            // 不能原样保存：解不开的内容里可能有没脱敏的地址。
            return UNDECODABLE;
        }
        return keepTail(redactUrls(new String(decoded, StandardCharsets.UTF_8)));
    }

    /** 一段消息变成可以保存的文本：脱敏，并截断到 1024 个字符。 */
    public static String sanitizeMessage(String message) {
        if (message == null) {
            return "";
        }
        String redacted = redactUrls(message);
        return redacted.length() <= MAX_MESSAGE_LENGTH
            ? redacted
            : redacted.substring(0, MAX_MESSAGE_LENGTH);
    }

    /** 把文本里所有 http 和 https 地址的查询串换成 &lt;redacted&gt;。 */
    public static String redactUrls(String text) {
        return URL_QUERY.matcher(text).replaceAll("$1?" + REDACTED);
    }

    /** 只保留末尾的 {@link #MAX_OUTPUT_BYTES} 个字节，不从一个字符的中间切开。 */
    private static String keepTail(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_OUTPUT_BYTES) {
            return text;
        }
        int start = bytes.length - MAX_OUTPUT_BYTES;
        while (isContinuationByte(bytes[start])) {
            start++;
        }
        return new String(bytes, start, bytes.length - start, StandardCharsets.UTF_8);
    }

    private static boolean isContinuationByte(byte value) {
        return (value & 0xC0) == 0x80;
    }
}
