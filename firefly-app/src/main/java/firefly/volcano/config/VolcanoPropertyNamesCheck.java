package firefly.volcano.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.BindHandler;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.UnboundConfigurationPropertiesException;
import org.springframework.boot.context.properties.bind.handler.NoUnboundElementsBindHandler;
import org.springframework.core.env.Environment;

import java.util.stream.Collectors;

/**
 * 启动时检查 firefly.volcano 下面有没有不认识的配置项；只在配置了 AK/SK 时进行。
 *
 * <p>Spring 默认忽略不认识的配置项。allowed-instance-ids 写错名字或者放错层级时，白名单就是空的，
 * 部署没有任何限制，而且没有人会发现。
 *
 * <p>不用 {@code @ConfigurationProperties(ignoreUnknownFields = false)}：它的启动失败报告会打印
 * 配置项的值，写错名字的密钥就进了日志。这里只给出名字。
 */
class VolcanoPropertyNamesCheck implements InitializingBean {

    private static final String PREFIX = "firefly.volcano";

    private final Environment environment;

    VolcanoPropertyNamesCheck(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        BindHandler handler = new NoUnboundElementsBindHandler(BindHandler.DEFAULT);
        try {
            Binder.get(environment)
                .bind(PREFIX, Bindable.of(VolcanoProperties.class), handler);
        } catch (BindException exception) {
            if (exception.getCause() instanceof UnboundConfigurationPropertiesException unbound) {
                // 不带上原来的异常：里面有配置项的值。
                throw new IllegalStateException(
                    "Unknown settings under "
                        + PREFIX
                        + ": "
                        + unbound.getUnboundProperties().stream()
                            .map(property -> property.getName().toString())
                            .collect(Collectors.joining(", ")));
            }
            throw exception;
        }
    }
}
