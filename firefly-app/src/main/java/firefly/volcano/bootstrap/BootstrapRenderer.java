package firefly.volcano.bootstrap;

import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.ArtifactHandling;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 把模板 volcano/bootstrap.sh 渲染成一次部署的命令。不访问数据库和网络。
 *
 * <p>所有字符串都以 Base64 嵌入，在目标机上解码之后使用，所以部署脚本和下载地址里的引号、$、反引号
 * 都不会被解释。直接嵌入的只有数字、十六进制的 SHA-256、处理方式和发布 ID。
 */
@Component
public class BootstrapRenderer {

    /**
     * RunCommand 要求命令内容不超过 16 KB。文档没有说清楚按 Base64 编码之前还是之后计算，这里按
     * 编码之后。
     */
    static final int MAX_CONTENT_LENGTH = 16 * 1024;

    /** 试算时 curl 配置（下载地址和请求头）的大小。 */
    static final int CURL_CONFIG_BUDGET = 2048;

    private static final String TEMPLATE = "volcano/bootstrap.sh";
    private static final Pattern PLACEHOLDER = Pattern.compile("@([A-Z][A-Z0-9_]*)@");
    private static final Pattern RELEASE_ID = Pattern.compile("[0-9]{14}-[0-9]+");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private final String template = loadTemplate();

    /**
     * 渲染一次部署的命令。
     *
     * @throws VolcanoException 制品的信息、下载地址或请求头里有不能渲染的内容
     *     （VOLCANO_COMMAND_INVALID），或者结果超过大小上限（VOLCANO_COMMAND_TOO_LARGE）
     */
    public RenderedCommand render(BootstrapInput input) {
        requireRenderable(input);
        String content = fill(input, curlConfig(input));
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new VolcanoException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                VolcanoErrorCodes.COMMAND_TOO_LARGE,
                "The command is "
                    + content.length()
                    + " bytes after Base64 encoding, the limit is "
                    + MAX_CONTENT_LENGTH);
        }
        return new RenderedCommand(content);
    }

    /**
     * 启动时用：按最坏的情况试算，scriptBytes 大小的部署脚本放不进一条命令时抛出异常。
     *
     * <p>最坏的情况是：curl 的配置占满 {@link #CURL_CONFIG_BUDGET}，其余的值都取允许的最大长度。
     */
    public void assertFits(int scriptBytes) {
        BootstrapInput longest =
            BootstrapInput.builder()
                .appName("a".repeat(64))
                .rootDir("/".repeat(128))
                .releaseId("0".repeat(14) + "-" + Long.MAX_VALUE)
                .handling(ArtifactHandling.TAR_GZ)
                // 上传名最长 128 个字符，扩展名最长 16 个。
                .targetName("a".repeat(128) + "." + "a".repeat(16))
                .executable(true)
                .sizeBytes(Long.MAX_VALUE)
                .sha256("0".repeat(64))
                .artifactName("a".repeat(255))
                .artifactVersion("a".repeat(64))
                .deployScript("a".repeat(scriptBytes))
                .timeoutSeconds(Integer.MAX_VALUE)
                .keepReleases(Integer.MAX_VALUE)
                .pipelineBuildId(Long.MAX_VALUE)
                .build();
        int length = fill(longest, "a".repeat(CURL_CONFIG_BUDGET)).length();
        if (length > MAX_CONTENT_LENGTH) {
            throw new IllegalStateException(
                "firefly.volcano.deploy.max-script-bytes is too large: a deploy script of "
                    + scriptBytes
                    + " bytes may need a command of "
                    + length
                    + " bytes, the limit is "
                    + MAX_CONTENT_LENGTH);
        }
    }

    private String fill(BootstrapInput input, String curlConfig) {
        Map<String, String> values =
            Map.ofEntries(
                Map.entry("RELEASE_ID", input.releaseId()),
                Map.entry("HANDLING", input.handling().name()),
                Map.entry("EXECUTABLE", input.executable() ? "1" : "0"),
                Map.entry("SIZE_BYTES", Long.toString(input.sizeBytes())),
                Map.entry("SHA256", input.sha256()),
                Map.entry("KEEP_RELEASES", Integer.toString(input.keepReleases())),
                Map.entry("TIMEOUT_SECONDS", Long.toString(input.timeoutSeconds())),
                Map.entry("PIPELINE_BUILD_ID", Long.toString(input.pipelineBuildId())),
                Map.entry("APP_NAME_B64", base64(input.appName())),
                Map.entry("ROOT_DIR_B64", base64(input.rootDir())),
                Map.entry("TARGET_NAME_B64", base64(input.targetName())),
                Map.entry("DEPLOY_SCRIPT_B64", base64(input.deployScript())),
                Map.entry("CURL_CONFIG_B64", base64(curlConfig)),
                Map.entry("ARTIFACT_NAME_B64", base64(input.artifactName())),
                Map.entry("ARTIFACT_VERSION_B64", base64(input.artifactVersion())));
        // 一次扫描完成替换，填进去的值不会再被当成占位符。
        String script =
            PLACEHOLDER
                .matcher(template)
                .replaceAll(
                    match -> {
                        String value = values.get(match.group(1));
                        if (value == null) {
                            throw new IllegalStateException(
                                "Unknown placeholder in " + TEMPLATE + ": " + match.group());
                        }
                        return Matcher.quoteReplacement(value);
                    });
        return base64(script);
    }

    /**
     * 制品的信息是制品库服务返回的，流水线服务没有检查过，而命令是以 runAs 的身份在目标机上执行的，
     * 不能原样信任。发布 ID 由 Firefly 生成，因为它会直接嵌入脚本，也一并核对。
     */
    private static void requireRenderable(BootstrapInput input) {
        if (!RELEASE_ID.matcher(input.releaseId()).matches()) {
            throw invalid("the release id is malformed");
        }
        if (!SHA256.matcher(input.sha256()).matches()) {
            throw invalid("the artifact SHA-256 is not 64 lowercase hexadecimal characters");
        }
        if (input.sizeBytes() < 0) {
            throw invalid("the artifact size is negative");
        }
        String targetName = input.targetName();
        if (!FILE_NAME.matcher(targetName).matches()
            || targetName.equals(".")
            || targetName.equals("..")) {
            throw invalid("the artifact file name contains unsupported characters");
        }
    }

    /** curl 配置文件的内容，目标机上从标准输入交给 curl，这样地址不会出现在进程参数里。 */
    private static String curlConfig(BootstrapInput input) {
        StringBuilder config = new StringBuilder();
        appendOption(config, "url", input.downloadUrl());
        new TreeMap<>(input.downloadHeaders())
            .forEach((name, value) -> appendOption(config, "header", name + ": " + value));
        return config.toString();
    }

    private static void appendOption(StringBuilder config, String option, String value) {
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw invalid("the download " + option + " contains control characters");
        }
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"");
        config.append(option).append(" = \"").append(escaped).append("\"\n");
    }

    /** 读入模板并去掉注释行（第一行除外），为部署脚本和下载地址省出空间。 */
    private static String loadTemplate() {
        try (InputStream input = new ClassPathResource(TEMPLATE).getInputStream()) {
            List<String> lines =
                new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            return lines.getFirst()
                + "\n"
                + lines.stream()
                    .skip(1)
                    .filter(line -> !line.stripLeading().startsWith("#"))
                    .collect(Collectors.joining("\n", "", "\n"));
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot read " + TEMPLATE, exception);
        }
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static VolcanoException invalid(String reason) {
        return new VolcanoException(
            HttpStatus.INTERNAL_SERVER_ERROR,
            VolcanoErrorCodes.COMMAND_INVALID,
            "The deploy command cannot be rendered: " + reason);
    }
}
