package firefly.volcano.config;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 配置了 AK/SK 时才成立，判断的办法与 {@link VolcanoProperties#isConfigured()} 相同。
 *
 * <p>只填了一个时条件不成立，但应用也启动不了：VolcanoProperties 的校验会报错。
 */
class VolcanoCredentialsCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return VolcanoProperties.isConfigured(
            property(context.getEnvironment(), "firefly.volcano.access-key-id"),
            property(context.getEnvironment(), "firefly.volcano.secret-access-key"));
    }

    private static String property(Environment environment, String name) {
        return Binder.get(environment).bind(name, String.class).orElse("");
    }
}
