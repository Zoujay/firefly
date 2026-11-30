package firefly.service.pluginbuild;

import firefly.bean.dto.JobBuildContext;
import firefly.bean.dto.message.TriggerPluginMessage;
import firefly.constant.BuildStatus;
import firefly.constant.PluginType;

public interface IPluginBuild {

    PluginType getPluginType();

    Long getPluginBuildIDByJobBuildID(Long jobBuildID);

    Long getJobBuildID(Long pluginBuildID);

    Long savePluginBuild(JobBuildContext jobBuildContext);

    /**
     * Marks the plugin build RUNNING inside the caller's Job RUNNING message transaction. It must
     * not do the plugin's work: {@link IPluginRunner#run} does that after the transaction commits.
     * Calling it again for the same attempt must succeed, so an interrupted run can be retried.
     */
    void startPluginBuild(Long id, Integer executionAttempt);

    Boolean updatePluginBuild(Long id, BuildStatus status, Integer executionAttempt);

    TriggerPluginMessage triggerPluginBuild(
        Long pluginBuildID, BuildStatus status, Integer executionAttempt);
}
