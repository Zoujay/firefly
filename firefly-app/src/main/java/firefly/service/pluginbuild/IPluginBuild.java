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
     * 在调用方的 Job RUNNING 消息事务内，把 Plugin 构建标记为 RUNNING。它不能执行 Plugin 的
     * 实际工作：那部分由 {@link IPluginRunner#run} 在事务提交后完成。对同一次尝试重复调用必须
     * 成功，这样被中断的运行才能重试。
     */
    void startPluginBuild(Long id, Integer executionAttempt);

    Boolean updatePluginBuild(Long id, BuildStatus status, Integer executionAttempt);

    TriggerPluginMessage triggerPluginBuild(
        Long pluginBuildID, BuildStatus status, Integer executionAttempt);
}
