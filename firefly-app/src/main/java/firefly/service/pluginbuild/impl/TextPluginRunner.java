package firefly.service.pluginbuild.impl;

import firefly.constant.BuildStatus;
import firefly.constant.PluginType;
import firefly.service.pluginbuild.IPluginRunner;
import firefly.service.pluginbuild.PluginExecution;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/** Mock TEXT plugin: logs the run and reports success. */
@Slf4j
@Component
public class TextPluginRunner implements IPluginRunner {

    @Override
    public PluginType getPluginType() {
        return PluginType.TEXT;
    }

    @Override
    public BuildStatus run(PluginExecution execution) {
        log.info(
            "Executing mock text plugin build: pluginBuildID={}, executionAttempt={}",
            execution.pluginBuildID(),
            execution.executionAttempt());
        return BuildStatus.SUCCESS;
    }
}
