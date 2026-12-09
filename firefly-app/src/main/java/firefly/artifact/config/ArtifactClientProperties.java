package firefly.artifact.config;

import lombok.Getter;
import lombok.Setter;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.Duration;

/**
 * 流水线服务这一侧与制品库有关的配置项（firefly.artifact.*）。
 *
 * <p>所有的值都直接写在 application.yaml 里，不走环境变量。不合法的配置在启动时就报错，而不是等到
 * 第一次调用制品库服务时才暴露。这里没有任何 TOS 设置：TOS 只由制品库服务访问。
 */
@Getter
@ConfigurationProperties("firefly.artifact")
public class ArtifactClientProperties implements InitializingBean {

    private final Service service = new Service();
    private final Trigger trigger = new Trigger();

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    /** 校验全部配置项；有问题时抛出异常，让启动失败。 */
    public void validate() {
        requireHttpUrl("firefly.artifact.service.base-url", service.getBaseUrl());
        requireTimeout("firefly.artifact.service.connect-timeout", service.getConnectTimeout());
        requireTimeout("firefly.artifact.service.read-timeout", service.getReadTimeout());
        if (trigger.getSelectableLimit() < 1) {
            throw invalid("firefly.artifact.trigger.selectable-limit must be a positive integer");
        }
    }

    private static void requireHttpUrl(String name, String value) {
        if (!StringUtils.hasText(value)) {
            throw invalid(name + " must not be blank");
        }
        URI url;
        try {
            url = URI.create(value.trim());
        } catch (IllegalArgumentException exception) {
            throw invalid(name + " is not a valid URL");
        }
        boolean http =
            "http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme());
        if (!http || !StringUtils.hasText(url.getHost())) {
            throw invalid(name + " must be an http or https URL");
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

    @Getter
    @Setter
    public static class Service {

        /** 制品库服务的地址。 */
        private String baseUrl = "http://localhost:9998";

        private Duration connectTimeout = Duration.ofSeconds(3);
        private Duration readTimeout = Duration.ofSeconds(10);
    }

    @Getter
    @Setter
    public static class Trigger {

        /**
         * 执行流水线时可以选择的制品数量：只能选最近上传的这么多个。对所有流水线生效，不能按
         * 流水线或制品库单独设置。
         */
        private int selectableLimit = 100;
    }
}
