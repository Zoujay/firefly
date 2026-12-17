package firefly.constant;

public enum PluginType {
    TEXT,
    /** 把触发源选中的制品部署到一台火山引擎 ECS 实例上，实现在 firefly.volcano 包里。 */
    VOLCANO_DEPLOY
}
