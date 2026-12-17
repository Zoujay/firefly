package firefly.volcano.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.function.Consumer;

class VolcanoDeployConfigParserTests {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final VolcanoProperties properties = new VolcanoProperties();
    private final VolcanoDeployConfigParser parser = new VolcanoDeployConfigParser(properties);

    @Test
    void parsesEveryField() {
        VolcanoDeployConfig config =
            parser.parse(valid().put("runAs", "deploy").put("timeoutSeconds", 120));

        assertEquals(
            new VolcanoDeployConfig(
                "i-ycexample0000000000",
                "order-service",
                "systemctl restart order-service\n",
                "deploy",
                120),
            config);
    }

    @Test
    void fillsInTheDefaults() {
        properties.getDeploy().setDefaultTimeout(Duration.ofSeconds(200));

        VolcanoDeployConfig config = parser.parse(valid());

        assertEquals("root", config.runAs());
        assertEquals(200, config.timeoutSeconds());
    }

    @Test
    void treatsExplicitNullsOfOptionalFieldsAsMissing() {
        VolcanoDeployConfig config =
            parser.parse(valid().putNull("runAs").putNull("timeoutSeconds"));

        assertEquals("root", config.runAs());
        assertEquals(300, config.timeoutSeconds());
    }

    @Test
    void rejectsAConfigThatIsNotAnObject() throws Exception {
        assertInvalid(assertThrows(VolcanoException.class, () -> parser.parse(null)), "pluginRaw");
        assertInvalid(
            assertThrows(VolcanoException.class, () -> parser.parse(NullNode.getInstance())),
            "pluginRaw must be a JSON object");
        for (String json : new String[] {"[]", "\"text\"", "1"}) {
            assertInvalid(
                assertThrows(
                    VolcanoException.class, () -> parser.parse(objectMapper.readTree(json))),
                "pluginRaw must be a JSON object");
        }
    }

    @Test
    void rejectsUnknownFields() {
        assertInvalid(config -> config.put("instanceID", "i-abc"), "unknown field 'instanceID'");
        assertInvalid(config -> config.put("region", "cn-beijing"), "unknown field 'region'");
    }

    @Test
    void rejectsMissingRequiredFields() {
        for (String field : new String[] {"instanceId", "appName", "deployScript"}) {
            assertInvalid(config -> config.remove(field), field + " is required");
            assertInvalid(config -> config.putNull(field), field + " is required");
        }
    }

    @Test
    void rejectsFieldsOfTheWrongType() {
        for (String field : new String[] {"instanceId", "appName", "deployScript", "runAs"}) {
            assertInvalid(config -> config.put(field, 1), field + " must be a string");
            assertInvalid(
                config -> config.putObject(field).put("a", "b"), field + " must be a string");
        }
        assertInvalid(config -> config.put("timeoutSeconds", "300"), "timeoutSeconds");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"", "i-", "ycexample", "I-abc", "i-abc_1", "i-abc/..", "i-abc\n", " i-abc"})
    void rejectsInvalidInstanceIds(String instanceId) {
        assertInvalid(config -> config.put("instanceId", instanceId), "instanceId must look like");
    }

    @Test
    void limitsTheLengthOfTheInstanceId() {
        String longest = "i-" + "a".repeat(62);

        assertEquals(longest, parser.parse(valid().put("instanceId", longest)).instanceId());
        assertInvalid(config -> config.put("instanceId", longest + "a"), "instanceId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "0", "order-service", "order_service-2"})
    void acceptsValidAppNames(String appName) {
        assertEquals(appName, parser.parse(valid().put("appName", appName)).appName());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "", ".", "..", "-a", "_a", "Order", "order.service", "a/b", "a b", "应用", "a\n"
        })
    void rejectsInvalidAppNames(String appName) {
        assertInvalid(config -> config.put("appName", appName), "appName must be");
    }

    @Test
    void limitsTheLengthOfTheAppName() {
        assertEquals(64, parser.parse(valid().put("appName", "a".repeat(64))).appName().length());
        assertInvalid(config -> config.put("appName", "a".repeat(65)), "appName must be");
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "_svc", "www-data", "deploy_1"})
    void acceptsValidUsers(String runAs) {
        assertEquals(runAs, parser.parse(valid().put("runAs", runAs)).runAs());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0root", "Root", "a.b", "a b", "root;id", "-u"})
    void rejectsInvalidUsers(String runAs) {
        assertInvalid(config -> config.put("runAs", runAs), "runAs must be");
    }

    @Test
    void limitsTheLengthOfTheUser() {
        assertEquals(32, parser.parse(valid().put("runAs", "a".repeat(32))).runAs().length());
        assertInvalid(config -> config.put("runAs", "a".repeat(33)), "runAs must be");
    }

    @Test
    void checksTheTimeoutRange() {
        assertEquals(30, parser.parse(valid().put("timeoutSeconds", 30)).timeoutSeconds());
        assertEquals(480, parser.parse(valid().put("timeoutSeconds", 480)).timeoutSeconds());

        String message = "timeoutSeconds must be an integer between 30 and 480";
        assertInvalid(config -> config.put("timeoutSeconds", 29), message);
        assertInvalid(config -> config.put("timeoutSeconds", 481), message);
        assertInvalid(config -> config.put("timeoutSeconds", -1), message);
        assertInvalid(config -> config.put("timeoutSeconds", 60.5), message);
        assertInvalid(config -> config.put("timeoutSeconds", 1L << 33), message);
        assertInvalid(config -> config.put("timeoutSeconds", true), message);
    }

    @Test
    void normalizesWindowsLineEndings() {
        VolcanoDeployConfig config =
            parser.parse(valid().put("deployScript", "set -e\r\necho 'a'\r\n\necho \r b\n"));

        assertEquals("set -e\necho 'a'\n\necho \r b\n", config.deployScript());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t\r\n"})
    void rejectsABlankScript(String script) {
        assertInvalid(
            config -> config.put("deployScript", script), "deployScript must not be blank");
    }

    @Test
    void rejectsAScriptWithNulCharacters() {
        assertInvalid(
            config -> config.put("deployScript", "echo a\0b"),
            "deployScript must not contain NUL characters");
    }

    /** 按 UTF-8 编码之后的字节数计算，并且是换行统一之后的内容。 */
    @Test
    void limitsTheSizeOfTheScriptInBytes() {
        properties.getDeploy().setMaxScriptBytes(12);

        assertEquals(
            "echo 中文", parser.parse(valid().put("deployScript", "echo 中文")).deployScript());
        assertEquals(
            "echo 12345\n\n",
            parser.parse(valid().put("deployScript", "echo 12345\r\n\n")).deployScript());
        assertInvalid(
            config -> config.put("deployScript", "echo 中文!!"),
            "deployScript is 13 bytes in UTF-8, the limit is 12");
    }

    private ObjectNode valid() {
        return objectMapper
            .createObjectNode()
            .put("instanceId", "i-ycexample0000000000")
            .put("appName", "order-service")
            .put("deployScript", "systemctl restart order-service\n");
    }

    private void assertInvalid(Consumer<ObjectNode> change, String message) {
        ObjectNode config = valid();
        change.accept(config);

        assertInvalid(assertThrows(VolcanoException.class, () -> parser.parse(config)), message);
    }

    private static void assertInvalid(VolcanoException exception, String message) {
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals(VolcanoErrorCodes.DEPLOY_CONFIG_INVALID, exception.getCode());
        assertTrue(exception.getMessage().contains(message), exception.getMessage());
    }
}
