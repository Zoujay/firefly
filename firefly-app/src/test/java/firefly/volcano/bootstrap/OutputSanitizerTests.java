package firefly.volcano.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

class OutputSanitizerTests {

    private static final String PRESIGNED =
        "https://bucket.tos-cn-beijing.volces.com/demo/app-1.0.0.jar"
            + "?X-Tos-Algorithm=TOS4-HMAC-SHA256&X-Tos-Signature=abc123";

    @Test
    void decodesTheOutput() {
        assertEquals("已部署\nok\n", OutputSanitizer.sanitizeOutput(base64("已部署\nok\n")));
        assertEquals("", OutputSanitizer.sanitizeOutput(""));
        assertEquals("", OutputSanitizer.sanitizeOutput(null));
    }

    @Test
    void acceptsBase64SplitIntoLines() {
        byte[] output = "x".repeat(300).getBytes(StandardCharsets.UTF_8);
        String wrapped = Base64.getMimeEncoder().encodeToString(output);

        assertTrue(wrapped.contains("\r\n"));
        assertEquals("x".repeat(300), OutputSanitizer.sanitizeOutput(wrapped));
    }

    @Test
    void replacesInvalidUtf8Bytes() {
        byte[] bytes = {'a', (byte) 0xFF, 'b'};

        assertEquals(
            "a\uFFFDb",
            OutputSanitizer.sanitizeOutput(Base64.getEncoder().encodeToString(bytes)));
    }

    /** 解不开的内容不能原样保存，里面可能有没脱敏的地址。 */
    @Test
    void doesNotKeepContentThatIsNotBase64() {
        // 末尾多出一个字符，长度不对。
        String output = OutputSanitizer.sanitizeOutput("QUJD" + "R");

        assertEquals("firefly: the command output is not valid Base64", output);
    }

    @Test
    void redactsTheQueryOfEveryUrl() {
        String text =
            "GET " + PRESIGNED + " failed\n<a href=\"HTTP://host/x?token=1\">?</a> 'https://h?a=b'";

        assertEquals(
            "GET https://bucket.tos-cn-beijing.volces.com/demo/app-1.0.0.jar?<redacted> failed\n"
                + "<a href=\"HTTP://host/x?<redacted>\">?</a> 'https://h?<redacted>'",
            OutputSanitizer.redactUrls(text));
        assertEquals(
            "url https://h/a?<redacted>",
            OutputSanitizer.sanitizeOutput(base64("url https://h/a?X-Tos-Signature=s")));
    }

    @Test
    void keepsTextWithoutAUrlQuery() {
        String text = "really? yes: http://host/path and a?b=c";

        assertEquals(text, OutputSanitizer.redactUrls(text));
    }

    @Test
    void keepsTheEndOfALongOutput() {
        String output = OutputSanitizer.sanitizeOutput(base64("a".repeat(20_000) + "END"));

        assertEquals(OutputSanitizer.MAX_OUTPUT_BYTES, output.length());
        assertTrue(output.endsWith("aEND"));
    }

    /** 上限按字节计算，并且不从一个字符的中间切开。 */
    @Test
    void truncatesBetweenCharacters() {
        // 每个字 3 字节，加上末尾的 1 字节：16384 = 3 × 5461 + 1，正好切在字符之间；再加 1 字节
        // 就会切在一个字的中间，那个字要整个去掉。
        String exact = OutputSanitizer.sanitizeOutput(base64("字".repeat(6000) + "!"));
        String shifted = OutputSanitizer.sanitizeOutput(base64("字".repeat(6000) + "!!"));

        assertEquals("字".repeat(5461) + "!", exact);
        assertEquals("字".repeat(5460) + "!!", shifted);
    }

    /** 先脱敏再截断，否则被切掉开头的地址就认不出来了。 */
    @Test
    void redactsBeforeTruncating() {
        String output =
            OutputSanitizer.sanitizeOutput(
                base64("x".repeat(20_000) + " " + PRESIGNED + "&pad=" + "p".repeat(16_380)));

        assertFalse(output.contains("X-Tos-Signature"), "the signature must not survive");
        assertFalse(output.contains("pppp"), "the rest of the query must not survive");
        assertTrue(output.endsWith("app-1.0.0.jar?<redacted>"));
    }

    @Test
    void sanitizesMessages() {
        assertEquals("", OutputSanitizer.sanitizeMessage(null));
        assertEquals(
            "cannot read https://h/a?<redacted>",
            OutputSanitizer.sanitizeMessage("cannot read https://h/a?sig=1"));
        assertEquals(1024, OutputSanitizer.sanitizeMessage("m".repeat(5000)).length());
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
