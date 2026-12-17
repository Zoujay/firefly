package firefly.volcano.config;

import firefly.artifact.config.ArtifactClientProperties;
import firefly.volcano.bootstrap.BootstrapRenderer;

import org.springframework.beans.factory.InitializingBean;

import java.time.Duration;

/**
 * 启动时的两项检查。它们要用到 {@link VolcanoProperties} 之外的东西，所以单独放在这里；只在配置了
 * AK/SK 时进行。
 *
 * <ul>
 *   <li>一次部署最长占用一个消息处理名额多久，不能超过 Kafka 的 max.poll.interval.ms。否则名额
 *       被部署占满时，监听线程会因为太久没有 poll 而被移出消费组。
 *   <li>max-script-bytes 大小的部署脚本一定放得进命令里。这样创建流水线时只需要检查脚本的大小。
 * </ul>
 */
public class VolcanoDeployLimitsCheck implements InitializingBean {

    /** 等待结果之外的零碎时间：渲染命令、读写部署记录。 */
    private static final Duration MARGIN = Duration.ofSeconds(10);

    private final VolcanoProperties properties;
    private final ArtifactClientProperties artifactProperties;
    private final Duration maxPollInterval;
    private final BootstrapRenderer bootstrapRenderer;

    public VolcanoDeployLimitsCheck(
        VolcanoProperties properties,
        ArtifactClientProperties artifactProperties,
        Duration maxPollInterval,
        BootstrapRenderer bootstrapRenderer) {
        this.properties = properties;
        this.artifactProperties = artifactProperties;
        this.maxPollInterval = maxPollInterval;
        this.bootstrapRenderer = bootstrapRenderer;
    }

    @Override
    public void afterPropertiesSet() {
        Duration longest = longestDeployment();
        if (longest.compareTo(maxPollInterval) > 0) {
            throw new IllegalStateException(
                "A deployment may take up to "
                    + longest.toSeconds()
                    + "s with the configured firefly.volcano and firefly.artifact.service timeouts,"
                    + " which exceeds the Kafka max.poll.interval.ms of "
                    + maxPollInterval.toSeconds()
                    + "s");
        }
        bootstrapRenderer.assertFits(properties.getDeploy().getMaxScriptBytes());
    }

    /**
     * 一次部署最长多久：取下载地址，然后是下面两条路中较长的一条，再加上期限到了之后的最后一次
     * 查询。
     *
     * <ul>
     *   <li>等待命令的结果：从发送命令算起，最多 max-timeout + wait-grace。
     *   <li>RunCommand 没有返回结果，按名称查找：一次调用的时间，加上 dispatch-lookup-window。默认
     *       配置下它比前一条短得多。
     * </ul>
     */
    private Duration longestDeployment() {
        VolcanoProperties.Deploy deploy = properties.getDeploy();
        ArtifactClientProperties.Service artifactService = artifactProperties.getService();
        Duration callTimeout = properties.getEcs().getCallTimeout();
        Duration waiting = deploy.getMaxTimeout().plus(deploy.getWaitGrace());
        Duration lookup = callTimeout.plus(deploy.getDispatchLookupWindow());
        return (waiting.compareTo(lookup) > 0 ? waiting : lookup)
            .plus(callTimeout)
            .plus(artifactService.getConnectTimeout())
            .plus(artifactService.getReadTimeout())
            .plus(MARGIN);
    }
}
