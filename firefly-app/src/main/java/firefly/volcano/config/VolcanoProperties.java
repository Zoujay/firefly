package firefly.volcano.config;

import lombok.Getter;
import lombok.Setter;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 部署插件的配置项（firefly.volcano.*）。
 *
 * <p>AK/SK 在不提交的 firefly-volcano-secret.yaml 里，其余的值直接写在 application.yaml 里，不走
 * 环境变量。
 *
 * <p>没有 AK/SK 时流水线服务照常启动，只是不能创建和执行部署，其余的值也就不校验。有 AK/SK 时，
 * 不合法的配置让启动失败，而不是等到第一次部署时才暴露。要用到别的配置项才能判断的两项检查在
 * {@link VolcanoDeployLimitsCheck} 里，不认识的配置项由 {@link VolcanoPropertyNamesCheck} 检查。
 *
 * <p>这个类有意不提供 toString()：里面有 SK。
 */
@Getter
@ConfigurationProperties("firefly.volcano")
public class VolcanoProperties implements InitializingBean {

    /** 实例 ID：i- 开头，后面是字母和数字，总长不超过 64。 */
    public static final Pattern INSTANCE_ID = Pattern.compile("i-[A-Za-z0-9]{1,62}");

    /** 云助手接受的命令超时范围。 */
    public static final Duration MIN_COMMAND_TIMEOUT = Duration.ofSeconds(30);
    public static final Duration MAX_COMMAND_TIMEOUT = Duration.ofSeconds(86_400);

    private static final Pattern REGION = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
    private static final Pattern ENDPOINT = Pattern.compile("[A-Za-z0-9.-]+(:[0-9]{1,5})?");
    private static final Pattern ROOT_DIR = Pattern.compile("(/[A-Za-z0-9._-]+)+");
    private static final int MAX_ROOT_DIR_LENGTH = 128;
    private static final int MAX_KEEP_RELEASES = 100;

    @Setter
    private String accessKeyId = "";

    @Setter
    private String secretAccessKey = "";

    /** 目标实例所在的地域，也决定 OpenAPI 的域名。 */
    @Setter
    private String region = "cn-beijing";

    private final Ecs ecs = new Ecs();
    private final Deploy deploy = new Deploy();

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    /** 是否配置了 AK/SK，也就是部署功能是否可用。 */
    public boolean isConfigured() {
        return isConfigured(accessKeyId, secretAccessKey);
    }

    /** {@link VolcanoCredentialsCondition} 在创建这个对象之前就要判断，所以单独放出来。 */
    static boolean isConfigured(String accessKeyId, String secretAccessKey) {
        return StringUtils.hasText(accessKeyId) && StringUtils.hasText(secretAccessKey);
    }

    /** 调用云助手用的域名。 */
    public String getEcsEndpoint() {
        return StringUtils.hasText(ecs.getEndpoint())
            ? ecs.getEndpoint().trim()
            : "ecs." + region + ".volcengineapi.com";
    }

    /** 校验配置；有问题时抛出异常，让启动失败。 */
    public void validate() {
        if (StringUtils.hasText(accessKeyId) != StringUtils.hasText(secretAccessKey)) {
            throw invalid(
                "firefly.volcano.access-key-id and firefly.volcano.secret-access-key must be set"
                    + " together");
        }
        if (!isConfigured()) {
            return;
        }

        if (region == null || !REGION.matcher(region).matches()) {
            throw invalid("firefly.volcano.region must be a region id such as cn-beijing");
        }
        if (!ENDPOINT.matcher(getEcsEndpoint()).matches()) {
            throw invalid(
                "firefly.volcano.ecs.endpoint must be a host or host:port without a scheme or a"
                    + " path");
        }
        requireTimeout("firefly.volcano.ecs.connect-timeout", ecs.getConnectTimeout());
        requireTimeout("firefly.volcano.ecs.read-timeout", ecs.getReadTimeout());
        validateDeploy();
    }

    private void validateDeploy() {
        requireTimeout("firefly.volcano.deploy.default-timeout", deploy.getDefaultTimeout());
        requireTimeout("firefly.volcano.deploy.max-timeout", deploy.getMaxTimeout());
        requireTimeout("firefly.volcano.deploy.wait-grace", deploy.getWaitGrace());
        requireTimeout("firefly.volcano.deploy.poll-interval", deploy.getPollInterval());
        requireTimeout(
            "firefly.volcano.deploy.dispatch-lookup-window", deploy.getDispatchLookupWindow());
        if (deploy.getDefaultTimeout().compareTo(MIN_COMMAND_TIMEOUT) < 0
            || deploy.getDefaultTimeout().compareTo(deploy.getMaxTimeout()) > 0
            || deploy.getMaxTimeout().compareTo(MAX_COMMAND_TIMEOUT) > 0) {
            throw invalid(
                "firefly.volcano.deploy timeouts must satisfy 30s <= default-timeout <="
                    + " max-timeout <= 86400s");
        }
        if (deploy.getPollInterval().compareTo(Duration.ofSeconds(1)) < 0) {
            throw invalid("firefly.volcano.deploy.poll-interval must not be shorter than 1s");
        }

        String rootDir = deploy.getRootDir();
        // ROOT_DIR 只限定了字符，"." 和 ".." 这样的路径段要另外排除。
        if (rootDir == null
            || rootDir.length() > MAX_ROOT_DIR_LENGTH
            || !ROOT_DIR.matcher(rootDir).matches()
            || (rootDir + "/").contains("/./")
            || (rootDir + "/").contains("/../")) {
            throw invalid(
                "firefly.volcano.deploy.root-dir must be an absolute directory other than /,"
                    + " such as /opt/firefly");
        }
        for (String instanceId : deploy.getAllowedInstanceIds()) {
            if (instanceId == null || !INSTANCE_ID.matcher(instanceId).matches()) {
                throw invalid(
                    "firefly.volcano.deploy.allowed-instance-ids contains an invalid instance id: "
                        + instanceId);
            }
        }
        if (deploy.getMaxScriptBytes() < 1) {
            throw invalid("firefly.volcano.deploy.max-script-bytes must be a positive integer");
        }
        if (deploy.getKeepReleases() < 1 || deploy.getKeepReleases() > MAX_KEEP_RELEASES) {
            throw invalid("firefly.volcano.deploy.keep-releases must be between 1 and 100");
        }
    }

    private static void requireTimeout(String name, Duration timeout) {
        if (timeout == null || timeout.toMillis() < 1 || timeout.toMillis() > Integer.MAX_VALUE) {
            throw invalid(name + " must be a positive duration");
        }
    }

    private static IllegalStateException invalid(String message) {
        return new IllegalStateException(message);
    }

    /** 怎样调用火山 ECS 的 OpenAPI。 */
    @Getter
    @Setter
    public static class Ecs {

        /** 留空时使用 ecs.&lt;region&gt;.volcengineapi.com；host 或 host:port，总是走 HTTPS。 */
        private String endpoint = "";

        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(15);

        /** 一次调用最长要多久。 */
        public Duration getCallTimeout() {
            return connectTimeout.plus(readTimeout);
        }
    }

    /** 部署本身的约束和等待方式。 */
    @Getter
    @Setter
    public static class Deploy {

        /** 目标机上的根目录；应用的目录是它下面以应用名命名的一级目录。 */
        private String rootDir = "/opt/firefly";

        /** 允许部署的实例；为空表示不限制。 */
        private List<String> allowedInstanceIds = List.of();

        private Duration defaultTimeout = Duration.ofSeconds(300);
        private Duration maxTimeout = Duration.ofSeconds(480);

        /** 命令超时之外，再多等多久才放弃等待结果。 */
        private Duration waitGrace = Duration.ofSeconds(60);

        private Duration pollInterval = Duration.ofSeconds(3);

        /** 不确定命令是否发出时，按名称查找多久；查询结果连续被拒绝这么久时，提前放弃。 */
        private Duration dispatchLookupWindow = Duration.ofSeconds(30);

        private int maxScriptBytes = 2048;

        /** 目标机上保留几个发布。 */
        private int keepReleases = 5;

        public boolean isInstanceAllowed(String instanceId) {
            return allowedInstanceIds.isEmpty() || allowedInstanceIds.contains(instanceId);
        }
    }
}
