package firefly.volcano.plugin;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 解析并校验 VOLCANO_DEPLOY Job 的 pluginRaw。不访问数据库和网络。
 *
 * <p>不合法时抛出 400 VOLCANO_DEPLOY_CONFIG_INVALID，消息里说明是哪个字段。
 */
@Component
public class VolcanoDeployConfigParser {

    private static final String INSTANCE_ID = "instanceId";
    private static final String APP_NAME = "appName";
    private static final String DEPLOY_SCRIPT = "deployScript";
    private static final String RUN_AS = "runAs";
    private static final String TIMEOUT_SECONDS = "timeoutSeconds";
    private static final List<String> FIELDS =
        List.of(INSTANCE_ID, APP_NAME, DEPLOY_SCRIPT, RUN_AS, TIMEOUT_SECONDS);

    private static final Pattern APP_NAME_FORMAT = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern RUN_AS_FORMAT = Pattern.compile("[a-z_][a-z0-9_-]{0,31}");
    private static final String DEFAULT_RUN_AS = "root";

    private final VolcanoProperties properties;

    public VolcanoDeployConfigParser(VolcanoProperties properties) {
        this.properties = properties;
    }

    public VolcanoDeployConfig parse(JsonNode pluginRaw) {
        if (pluginRaw == null || !pluginRaw.isObject()) {
            throw invalid("pluginRaw must be a JSON object");
        }
        rejectUnknownFields(pluginRaw);

        String instanceId = requiredText(pluginRaw, INSTANCE_ID);
        if (!VolcanoProperties.INSTANCE_ID.matcher(instanceId).matches()) {
            throw invalid("instanceId must look like i-xxxx and have at most 64 characters");
        }
        String appName = requiredText(pluginRaw, APP_NAME);
        if (!APP_NAME_FORMAT.matcher(appName).matches()) {
            throw invalid(
                "appName must be 1 to 64 characters of a-z, 0-9, '_' and '-', starting with a"
                    + " letter or a digit");
        }
        return new VolcanoDeployConfig(
            instanceId,
            appName,
            deployScript(pluginRaw),
            runAs(pluginRaw),
            timeoutSeconds(pluginRaw));
    }

    /** 多出来的字段多半是拼写错误，例如 instanceID。忽略它等于把错误当成"没填"。 */
    private static void rejectUnknownFields(JsonNode pluginRaw) {
        Iterator<String> names = pluginRaw.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!FIELDS.contains(name)) {
                throw invalid("unknown field '" + name + "'; supported fields are " + FIELDS);
            }
        }
    }

    private String deployScript(JsonNode pluginRaw) {
        String script = requiredText(pluginRaw, DEPLOY_SCRIPT).replace("\r\n", "\n");
        if (script.isBlank()) {
            throw invalid("deployScript must not be blank");
        }
        if (script.indexOf('\0') >= 0) {
            throw invalid("deployScript must not contain NUL characters");
        }
        int maxBytes = properties.getDeploy().getMaxScriptBytes();
        int size = script.getBytes(StandardCharsets.UTF_8).length;
        if (size > maxBytes) {
            throw invalid(
                "deployScript is " + size + " bytes in UTF-8, the limit is " + maxBytes);
        }
        return script;
    }

    private static String runAs(JsonNode pluginRaw) {
        if (!pluginRaw.hasNonNull(RUN_AS)) {
            return DEFAULT_RUN_AS;
        }
        String runAs = requiredText(pluginRaw, RUN_AS);
        if (!RUN_AS_FORMAT.matcher(runAs).matches()) {
            throw invalid(
                "runAs must be 1 to 32 characters of a-z, 0-9, '_' and '-', starting with a"
                    + " letter or '_'");
        }
        return runAs;
    }

    private int timeoutSeconds(JsonNode pluginRaw) {
        if (!pluginRaw.hasNonNull(TIMEOUT_SECONDS)) {
            return (int) properties.getDeploy().getDefaultTimeout().toSeconds();
        }
        JsonNode value = pluginRaw.get(TIMEOUT_SECONDS);
        long min = VolcanoProperties.MIN_COMMAND_TIMEOUT.toSeconds();
        long max = properties.getDeploy().getMaxTimeout().toSeconds();
        if (!value.isIntegralNumber()
            || !value.canConvertToInt()
            || value.intValue() < min
            || value.intValue() > max) {
            throw invalid("timeoutSeconds must be an integer between " + min + " and " + max);
        }
        return value.intValue();
    }

    private static String requiredText(JsonNode pluginRaw, String field) {
        JsonNode value = pluginRaw.get(field);
        if (value == null || value.isNull()) {
            throw invalid(field + " is required");
        }
        if (!value.isTextual()) {
            throw invalid(field + " must be a string");
        }
        return value.textValue();
    }

    private static VolcanoException invalid(String message) {
        return new VolcanoException(
            HttpStatus.BAD_REQUEST,
            VolcanoErrorCodes.DEPLOY_CONFIG_INVALID,
            "Invalid VOLCANO_DEPLOY config: " + message);
    }
}
