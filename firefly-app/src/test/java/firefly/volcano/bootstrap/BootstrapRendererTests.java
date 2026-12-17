package firefly.volcano.bootstrap;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.ArtifactHandling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

class BootstrapRendererTests {

    private static final String SHA256 = "0123456789abcdef".repeat(4);
    private static final String URL =
        "https://bucket.tos-cn-beijing.volces.com/demo/order-service-1.8.2.jar?X-Tos-Signature=s";
    private static final String SCRIPT =
        "echo \"$HOME\" 'single' `backticks` $(id) @SHA256@ \\ 中文\n";

    private final BootstrapRenderer renderer = new BootstrapRenderer();

    @Test
    void rendersAFileDeployment() {
        String script = render(input().build());

        assertTrue(script.startsWith("#!/bin/bash\nset -u\n"), script.substring(0, 60));
        assertEquals("20261217081000-12", literal(script, "RELEASE_ID"));
        assertEquals("FILE", literal(script, "HANDLING"));
        assertEquals("0", literal(script, "EXECUTABLE"));
        assertEquals("48211736", literal(script, "EXPECTED_SIZE"));
        assertEquals(SHA256, literal(script, "EXPECTED_SHA256"));
        assertEquals("5", literal(script, "KEEP_RELEASES"));
        assertEquals("300", literal(script, "TIMEOUT_SECONDS"));
        assertEquals("5001", literal(script, "export FIREFLY_PIPELINE_BUILD_ID"));
        assertEquals("order-service", decoded(script, "APP_NAME=\"$(b64 '"));
        assertEquals("/opt/firefly", decoded(script, "ROOT_DIR=\"$(b64 '"));
        assertEquals("order-service.jar", decoded(script, "TARGET_NAME=\"$(b64 '"));
        assertEquals(
            "order-service-1.8.2.jar", decoded(script, "FIREFLY_ARTIFACT_NAME=\"$(b64 '"));
        assertEquals("1.8.2", decoded(script, "FIREFLY_ARTIFACT_VERSION=\"$(b64 '"));
    }

    @Test
    void rendersAnExecutableAndArchives() {
        String binary = render(input().targetName("gateway").executable(true).build());
        assertEquals("1", literal(binary, "EXECUTABLE"));
        assertEquals("gateway", decoded(binary, "TARGET_NAME=\"$(b64 '"));

        assertEquals(
            "TAR_GZ",
            literal(render(input().handling(ArtifactHandling.TAR_GZ).build()), "HANDLING"));
        assertEquals(
            "ZIP", literal(render(input().handling(ArtifactHandling.ZIP).build()), "HANDLING"));
    }

    /** 部署脚本和地址只以 Base64 出现，里面的引号、$、反引号和占位符都不会被解释。 */
    @Test
    void embedsTextOnlyAsBase64() {
        String script = render(input().build());

        assertEquals(SCRIPT, decoded(script, "\nb64 '"));
        assertFalse(script.contains("backticks"), "the deploy script must be encoded");
        assertFalse(script.contains("volces.com"), "the download URL must be encoded");
        assertFalse(script.contains("X-Tos-Signature"), "the download URL must be encoded");
        assertFalse(
            Pattern.compile("@[A-Z][A-Z0-9_]*@").matcher(script).find(), "a placeholder is left");
    }

    @Test
    void removesTheCommentsOfTheTemplate() {
        String script = render(input().build());

        assertEquals(
            0, script.lines().skip(1).filter(line -> line.stripLeading().startsWith("#")).count());
        assertTrue(script.lines().count() > 100, "only the comments are removed");
    }

    @Test
    void passesTheUrlAndTheHeadersToCurl() {
        String config =
            curlConfig(
                render(
                    input()
                        .downloadHeaders(Map.of("If-Match", "\"etag\"", "A-Header", "C:\\x"))
                        .build()));

        assertEquals(
            "url = \"" + URL + "\"\n"
                + "header = \"A-Header: C:\\\\x\"\n"
                + "header = \"If-Match: \\\"etag\\\"\"\n",
            config);
    }

    @Test
    void escapesTheUrlForCurl() {
        BootstrapInput input =
            input().downloadUrl("https://h/a\"b\\c").downloadHeaders(Map.of()).build();

        assertEquals("url = \"https://h/a\\\"b\\\\c\"\n", curlConfig(render(input)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r", "\0", "\t", "\u007f"})
    void rejectsControlCharactersInTheDownload(String control) {
        assertInvalid(
            input -> input.downloadUrl(URL + control + "output = /etc/passwd"),
            "the download url contains control characters");
        assertInvalid(
            input -> input.downloadHeaders(Map.of("If-Match", "a" + control + "b")),
            "the download header contains control characters");
        assertInvalid(
            input -> input.downloadHeaders(Map.of("If" + control, "a")),
            "the download header contains control characters");
    }

    /** 制品的信息是制品库服务返回的，直接嵌入命令之前要核对。 */
    @Test
    void rejectsAnInvalidSha256() {
        for (String value :
            new String[] {
                "", "abc", SHA256.toUpperCase(), SHA256 + "0", SHA256 + "\n", "'; rm -rf / #"
            }) {
            assertInvalid(
                input -> input.sha256(value),
                "the artifact SHA-256 is not 64 lowercase hexadecimal characters");
        }
    }

    @Test
    void rejectsANegativeSize() {
        assertInvalid(input -> input.sizeBytes(-1), "the artifact size is negative");
        assertDoesNotThrow(() -> renderer.render(input().sizeBytes(0).build()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "..", "../evil", "a/b", "a b", "a;b", "应用.jar", "a\n"})
    void rejectsAnInvalidFileName(String targetName) {
        assertInvalid(input -> input.targetName(targetName), "the artifact file name");
    }

    @Test
    void rejectsAMalformedReleaseId() {
        assertInvalid(input -> input.releaseId("'; id; '"), "the release id is malformed");
    }

    @Test
    void rejectsACommandThatIsTooLarge() {
        VolcanoException exception =
            assertThrows(
                VolcanoException.class,
                () -> renderer.render(input().downloadUrl(URL + "a".repeat(8000)).build()));

        assertEquals(VolcanoErrorCodes.COMMAND_TOO_LARGE, exception.getCode());
        assertTrue(exception.getMessage().contains("the limit is 16384"), exception.getMessage());
    }

    /** 设计文档给出的数字：最坏情况下部署脚本最多大约 2550 字节。 */
    @Test
    void fitsTheDefaultScriptLimitIntoACommand() {
        assertDoesNotThrow(() -> renderer.assertFits(2048));
        assertDoesNotThrow(() -> renderer.assertFits(2530));

        IllegalStateException exception =
            assertThrows(IllegalStateException.class, () -> renderer.assertFits(2570));
        assertTrue(
            exception
                .getMessage()
                .startsWith("firefly.volcano.deploy.max-script-bytes is too large"),
            exception.getMessage());
    }

    /** assertFits 通过的大小，在其余的值都取允许的最大长度时确实渲染得出来。 */
    @Test
    void rendersTheWorstCaseThatAssertFitsAccepts() {
        String header = "header = \"If-Match: x\"\n";
        int urlLength =
            BootstrapRenderer.CURL_CONFIG_BUDGET - header.length() - "url = \"\"\n".length();
        BootstrapInput worst =
            input()
                .appName("a".repeat(64))
                .rootDir("/" + "r".repeat(127))
                .releaseId("20261217081000-" + Long.MAX_VALUE)
                .handling(ArtifactHandling.TAR_GZ)
                .targetName("u".repeat(128) + ".tar.gz")
                .sizeBytes(Long.MAX_VALUE)
                .artifactName("n".repeat(255))
                .artifactVersion("v".repeat(64))
                .downloadUrl("https://h/" + "p".repeat(urlLength - "https://h/".length()))
                .downloadHeaders(Map.of("If-Match", "x"))
                .deployScript("s".repeat(2048))
                .timeoutSeconds(86_400)
                .keepReleases(100)
                .pipelineBuildId(Long.MAX_VALUE)
                .build();

        int length = renderer.render(worst).content().length();

        assertTrue(length <= BootstrapRenderer.MAX_CONTENT_LENGTH, "length=" + length);
    }

    @Test
    void doesNotPrintTheContent() {
        BootstrapInput input = input().build();
        RenderedCommand command = renderer.render(input);

        assertFalse(command.toString().contains(command.content()));
        assertFalse(input.toString().contains("X-Tos-Signature"), input.toString());
        assertFalse(input.toString().contains("backticks"), input.toString());
    }

    private String render(BootstrapInput input) {
        return decode(renderer.render(input).content());
    }

    private static String curlConfig(String script) {
        return decoded(script, "http_code=\"$(b64 '");
    }

    /** 直接嵌入的值，例如 HANDLING='FILE'。 */
    private static String literal(String script, String name) {
        Matcher matcher = Pattern.compile("(?m)^" + name + "='([^']*)'$").matcher(script);
        assertTrue(matcher.find(), name);
        return matcher.group(1);
    }

    /** 以 Base64 嵌入的值：prefix 之后、下一个单引号之前的内容，解码之后返回。 */
    private static String decoded(String script, String prefix) {
        int start = script.indexOf(prefix);
        assertTrue(start >= 0, prefix);
        start += prefix.length();
        return decode(script.substring(start, script.indexOf('\'', start)));
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static BootstrapInput.BootstrapInputBuilder input() {
        return BootstrapInput.builder()
            .appName("order-service")
            .rootDir("/opt/firefly")
            .releaseId("20261217081000-12")
            .handling(ArtifactHandling.FILE)
            .targetName("order-service.jar")
            .executable(false)
            .sizeBytes(48_211_736)
            .sha256(SHA256)
            .artifactName("order-service-1.8.2.jar")
            .artifactVersion("1.8.2")
            .downloadUrl(URL)
            .downloadHeaders(Map.of("If-Match", "\"etag\""))
            .deployScript(SCRIPT)
            .timeoutSeconds(300)
            .keepReleases(5)
            .pipelineBuildId(5001);
    }

    private void assertInvalid(
        UnaryOperator<BootstrapInput.BootstrapInputBuilder> change, String message) {
        BootstrapInput input = change.apply(input()).build();

        VolcanoException exception =
            assertThrows(VolcanoException.class, () -> renderer.render(input));

        assertEquals(VolcanoErrorCodes.COMMAND_INVALID, exception.getCode());
        assertTrue(exception.getMessage().contains(message), exception.getMessage());
        assertFalse(exception.getMessage().contains("X-Tos-Signature"), exception.getMessage());
    }
}
