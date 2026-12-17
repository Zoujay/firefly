package firefly.volcano.plugin;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.PluginType;
import firefly.constant.TriggerOrigin;
import firefly.volcano.client.CloudAssistantStatus;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.client.VolcanoEcsClient;
import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.dao.VolcanoDeployConfigDao;
import firefly.volcano.dto.VolcanoDeployPluginDto;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.VolcanoDeployConfigEntity;
import firefly.volcano.support.FakeVolcanoEcsClient;
import firefly.volcano.support.MutableClock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

class VolcanoDeployPluginConfigTests {

    private static final String INSTANCE_ID = "i-ycexample0000000000";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final VolcanoProperties properties = new VolcanoProperties();
    private final VolcanoDeployConfigDao configDao = mock(VolcanoDeployConfigDao.class);
    private final FakeVolcanoEcsClient ecs = new FakeVolcanoEcsClient();
    private final VolcanoDeployPluginConfig pluginConfig = pluginConfig(ecs);

    @Test
    void acceptsAnInstanceThatIsOnline() {
        assertEquals(PluginType.VOLCANO_DEPLOY, pluginConfig.getPluginType());
        assertDoesNotThrow(() -> validate(valid()));

        assertEquals(List.of(INSTANCE_ID), ecs.statusQueries());
        verifyNoInteractions(configDao);
    }

    /** 没有凭据时最先报告这一项，配置写得对不对都一样。 */
    @Test
    void rejectsWithoutCredentials() {
        VolcanoDeployPluginConfig withoutClient = pluginConfig(null);

        VolcanoException exception =
            assertThrows(
                VolcanoException.class,
                () -> withoutClient.validateBeforeCreate(null, request(TriggerOrigin.GITHUB)));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getStatus());
        assertEquals(VolcanoErrorCodes.NOT_CONFIGURED, exception.getCode());
    }

    @Test
    void rejectsAnInvalidConfigBeforeCallingVolcano() {
        assertRejected(
            valid().put("appName", ".."),
            HttpStatus.BAD_REQUEST,
            VolcanoErrorCodes.DEPLOY_CONFIG_INVALID);
        assertEquals(List.of(), ecs.statusQueries());
    }

    @ParameterizedTest
    @EnumSource(value = TriggerOrigin.class, names = "ARTIFACT", mode = EnumSource.Mode.EXCLUDE)
    void rejectsOtherTriggerOrigins(TriggerOrigin triggerOrigin) {
        VolcanoException exception =
            assertThrows(
                VolcanoException.class,
                () -> pluginConfig.validateBeforeCreate(valid(), request(triggerOrigin)));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals(VolcanoErrorCodes.TRIGGER_ORIGIN_INVALID, exception.getCode());
        assertEquals(List.of(), ecs.statusQueries());
    }

    @Test
    void rejectsAnInstanceThatIsNotAllowed() {
        properties.getDeploy().setAllowedInstanceIds(List.of("i-other"));

        assertRejected(
            valid(), HttpStatus.BAD_REQUEST, VolcanoErrorCodes.INSTANCE_NOT_ALLOWED);
        assertEquals(List.of(), ecs.statusQueries());

        properties.getDeploy().setAllowedInstanceIds(List.of("i-other", INSTANCE_ID));
        assertDoesNotThrow(() -> validate(valid()));
    }

    @Test
    void rejectsAnUnknownInstance() {
        ecs.onStatus(instanceId -> Optional.empty());

        VolcanoException exception =
            assertRejected(
                valid(), HttpStatus.BAD_REQUEST, VolcanoErrorCodes.INSTANCE_NOT_FOUND);

        assertTrue(exception.getMessage().contains("cn-beijing"), exception.getMessage());
    }

    @Test
    void rejectsAnInstanceThatIsNotLinux() {
        ecs.onStatus(instanceId -> status("Windows", "Running"));
        assertRejected(
            valid(), HttpStatus.BAD_REQUEST, VolcanoErrorCodes.INSTANCE_NOT_SUPPORTED);

        ecs.onStatus(instanceId -> status("linux", "Running"));
        assertDoesNotThrow(() -> validate(valid()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Offline", "NotInstalled", ""})
    void rejectsAnInstanceWhoseAgentIsNotRunning(String agentStatus) {
        ecs.onStatus(instanceId -> status("Linux", agentStatus));

        assertRejected(valid(), HttpStatus.CONFLICT, VolcanoErrorCodes.AGENT_NOT_RUNNING);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void reportsAFailedQuery(Kind kind) {
        ecs.onStatus(
            instanceId -> {
                throw FakeVolcanoEcsClient.failure("DescribeCloudAssistantStatus", kind);
            });

        VolcanoException exception =
            assertRejected(valid(), HttpStatus.BAD_GATEWAY, VolcanoErrorCodes.API_FAILED);

        assertTrue(
            exception.getMessage().contains("DescribeCloudAssistantStatus failed: " + kind),
            exception.getMessage());
    }

    /** 保存的是补上默认值、统一换行之后的配置。 */
    @Test
    void savesTheParsedConfig() {
        when(configDao.save(any()))
            .thenAnswer(
                invocation ->
                    invocation.<VolcanoDeployConfigEntity>getArgument(0).setId(77L));

        Long id = pluginConfig.savePlugin(valid().put("deployScript", "echo a\r\necho b"), 5L);

        assertEquals(77L, id);
        ArgumentCaptor<VolcanoDeployConfigEntity> saved =
            ArgumentCaptor.forClass(VolcanoDeployConfigEntity.class);
        Mockito.verify(configDao).save(saved.capture());
        assertEquals(
            new VolcanoDeployConfigEntity()
                .setId(77L)
                .setJobConfigId(5L)
                .setInstanceId(INSTANCE_ID)
                .setAppName("order-service")
                .setRunAs("root")
                .setTimeoutSeconds(300)
                .setDeployScript("echo a\necho b")
                .setCreatedAt(LocalDateTime.parse("2026-12-17T08:10:00.123456")),
            saved.getValue());
        assertEquals(List.of(), ecs.statusQueries(), "no remote call inside the transaction");
    }

    @Test
    void returnsTheSavedConfig() {
        when(configDao.findById(77L))
            .thenReturn(
                Optional.of(
                    new VolcanoDeployConfigEntity()
                        .setId(77L)
                        .setJobConfigId(5L)
                        .setInstanceId(INSTANCE_ID)
                        .setAppName("order-service")
                        .setRunAs("deploy")
                        .setTimeoutSeconds(120)
                        .setDeployScript("echo a")));

        VolcanoDeployPluginDto plugin = (VolcanoDeployPluginDto) pluginConfig.getPlugin(77L);

        assertEquals(77L, plugin.getID());
        assertEquals(5L, plugin.getJobConfigID());
        assertEquals(INSTANCE_ID, plugin.getInstanceId());
        assertEquals("order-service", plugin.getAppName());
        assertEquals("deploy", plugin.getRunAs());
        assertEquals(120, plugin.getTimeoutSeconds());
        assertEquals("echo a", plugin.getDeployScript());
        assertNull(pluginConfig.getPlugin(78L));
    }

    private VolcanoDeployPluginConfig pluginConfig(VolcanoEcsClient client) {
        ObjectProvider<VolcanoEcsClient> provider =
            new ObjectProvider<>() {
                @Override
                public Stream<VolcanoEcsClient> stream() {
                    return Stream.ofNullable(client);
                }
            };
        return new VolcanoDeployPluginConfig(
            new VolcanoDeployConfigParser(properties),
            configDao,
            properties,
            provider,
            new MutableClock(Instant.parse("2026-12-17T08:10:00.123456789Z")));
    }

    private void validate(ObjectNode pluginRaw) {
        pluginConfig.validateBeforeCreate(pluginRaw, request(TriggerOrigin.ARTIFACT));
    }

    private VolcanoException assertRejected(ObjectNode pluginRaw, HttpStatus status, String code) {
        VolcanoException exception =
            assertThrows(VolcanoException.class, () -> validate(pluginRaw));
        assertEquals(status, exception.getStatus());
        assertEquals(code, exception.getCode());
        return exception;
    }

    private static PipelineConfigRequest request(TriggerOrigin triggerOrigin) {
        PipelineConfigRequest request = new PipelineConfigRequest();
        request.setTriggerOrigin(triggerOrigin);
        return request;
    }

    private static Optional<CloudAssistantStatus> status(String osType, String status) {
        return Optional.of(
            new CloudAssistantStatus(INSTANCE_ID, osType, status, "1.0.0", ""));
    }

    private ObjectNode valid() {
        return objectMapper
            .createObjectNode()
            .put("instanceId", INSTANCE_ID)
            .put("appName", "order-service")
            .put("deployScript", "echo a\n");
    }
}
