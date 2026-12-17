package firefly.volcano.plugin;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.bean.dto.AbstractPluginDto;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.PluginType;
import firefly.constant.TriggerOrigin;
import firefly.service.pluginconfig.IPluginConfig;
import firefly.volcano.client.CloudAssistantStatus;
import firefly.volcano.client.VolcanoApiException;
import firefly.volcano.client.VolcanoEcsClient;
import firefly.volcano.config.VolcanoProperties;
import firefly.volcano.dao.VolcanoDeployConfigDao;
import firefly.volcano.dto.VolcanoDeployPluginDto;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.VolcanoDeployConfigEntity;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * VOLCANO_DEPLOY Job 的配置。
 *
 * <p>类上有意不加 {@code @Transactional}：{@link #validateBeforeCreate} 里有远程调用，必须在事务
 * 之外。只有读写数据库的两个方法使用事务。
 */
@Service
public class VolcanoDeployPluginConfig implements IPluginConfig {

    private static final String LINUX = "Linux";
    private static final String AGENT_RUNNING = "Running";

    private final VolcanoDeployConfigParser configParser;
    private final VolcanoDeployConfigDao configDao;
    private final VolcanoProperties properties;
    private final ObjectProvider<VolcanoEcsClient> ecsClient;
    private final Clock clock;

    public VolcanoDeployPluginConfig(
        VolcanoDeployConfigParser configParser,
        VolcanoDeployConfigDao configDao,
        VolcanoProperties properties,
        ObjectProvider<VolcanoEcsClient> ecsClient,
        Clock clock) {
        this.configParser = configParser;
        this.configDao = configDao;
        this.properties = properties;
        this.ecsClient = ecsClient;
        this.clock = clock;
    }

    @Override
    public PluginType getPluginType() {
        return PluginType.VOLCANO_DEPLOY;
    }

    /** 依次检查，前一项不通过就不做后一项；最后一项是远程调用。 */
    @Override
    public void validateBeforeCreate(JsonNode pluginRaw, PipelineConfigRequest request) {
        VolcanoEcsClient client = ecsClient.getIfAvailable();
        if (client == null) {
            throw new VolcanoException(
                HttpStatus.SERVICE_UNAVAILABLE,
                VolcanoErrorCodes.NOT_CONFIGURED,
                "Volcano ECS credentials are not configured on the pipeline service");
        }
        VolcanoDeployConfig config = configParser.parse(pluginRaw);
        if (request.getTriggerOrigin() != TriggerOrigin.ARTIFACT) {
            throw new VolcanoException(
                HttpStatus.BAD_REQUEST,
                VolcanoErrorCodes.TRIGGER_ORIGIN_INVALID,
                "A VOLCANO_DEPLOY job requires the trigger origin ARTIFACT, actual "
                    + request.getTriggerOrigin());
        }
        requireDeployable(config.instanceId(), client);
    }

    /** 再解析一次，不做远程调用：调用它的是创建流水线的事务。 */
    @Override
    @Transactional
    public Long savePlugin(JsonNode pluginRaw, Long jobConfigID) {
        VolcanoDeployConfig config = configParser.parse(pluginRaw);
        VolcanoDeployConfigEntity entity =
            new VolcanoDeployConfigEntity()
                .setJobConfigId(jobConfigID)
                .setInstanceId(config.instanceId())
                .setAppName(config.appName())
                .setRunAs(config.runAs())
                .setTimeoutSeconds(config.timeoutSeconds())
                .setDeployScript(config.deployScript())
                .setCreatedAt(
                    LocalDateTime.ofInstant(
                        clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC));
        return configDao.save(entity).getId();
    }

    @Override
    @Transactional(readOnly = true)
    public AbstractPluginDto getPlugin(Long id) {
        return configDao.findById(id).map(VolcanoDeployPluginConfig::toDto).orElse(null);
    }

    /** 实例允许部署，并且此刻可以接收命令。之后实例被停止或释放，部署会在执行时失败。 */
    private void requireDeployable(String instanceId, VolcanoEcsClient client) {
        if (!properties.getDeploy().isInstanceAllowed(instanceId)) {
            throw new VolcanoException(
                HttpStatus.BAD_REQUEST,
                VolcanoErrorCodes.INSTANCE_NOT_ALLOWED,
                "Instance is not in firefly.volcano.deploy.allowed-instance-ids: " + instanceId);
        }

        CloudAssistantStatus status = describeStatus(instanceId, client);
        if (!LINUX.equalsIgnoreCase(status.osType())) {
            throw new VolcanoException(
                HttpStatus.BAD_REQUEST,
                VolcanoErrorCodes.INSTANCE_NOT_SUPPORTED,
                "Only Linux instances are supported: instance "
                    + instanceId
                    + " reports OS type '"
                    + status.osType()
                    + "'");
        }
        if (!AGENT_RUNNING.equals(status.status())) {
            throw new VolcanoException(
                HttpStatus.CONFLICT,
                VolcanoErrorCodes.AGENT_NOT_RUNNING,
                "The cloud assistant agent of instance "
                    + instanceId
                    + " is not Running: '"
                    + status.status()
                    + "'");
        }
    }

    private CloudAssistantStatus describeStatus(String instanceId, VolcanoEcsClient client) {
        try {
            return client
                .describeCloudAssistantStatus(instanceId)
                .orElseThrow(
                    () ->
                        new VolcanoException(
                            HttpStatus.BAD_REQUEST,
                            VolcanoErrorCodes.INSTANCE_NOT_FOUND,
                            "Instance was not found in region "
                                + properties.getRegion()
                                + ": "
                                + instanceId));
        } catch (VolcanoApiException exception) {
            throw new VolcanoException(
                HttpStatus.BAD_GATEWAY,
                VolcanoErrorCodes.API_FAILED,
                "Cannot check instance " + instanceId + ": " + exception.getMessage());
        }
    }

    private static VolcanoDeployPluginDto toDto(VolcanoDeployConfigEntity entity) {
        VolcanoDeployPluginDto dto =
            new VolcanoDeployPluginDto()
                .setJobConfigID(entity.getJobConfigId())
                .setInstanceId(entity.getInstanceId())
                .setAppName(entity.getAppName())
                .setDeployScript(entity.getDeployScript())
                .setRunAs(entity.getRunAs())
                .setTimeoutSeconds(entity.getTimeoutSeconds());
        dto.setID(entity.getId());
        return dto;
    }
}
