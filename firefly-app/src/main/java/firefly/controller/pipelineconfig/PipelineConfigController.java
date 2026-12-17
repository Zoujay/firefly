package firefly.controller.pipelineconfig;

import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.bean.vo.response.PipelineConfigResponse;
import firefly.service.pipelineconfig.IPipelineConfigService;
import firefly.service.pluginconfig.PluginConfigPreparer;
import firefly.service.triggerorigin.TriggerOriginPreparer;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@RestController
public class PipelineConfigController {

    @Autowired
    private IPipelineConfigService pipelineConfig;

    @Autowired
    private TriggerOriginPreparer triggerOriginPreparer;

    @Autowired
    private PluginConfigPreparer pluginConfigPreparer;

    @RequestMapping(value = "/create/pipeline", method = RequestMethod.POST)
    public String CreatePipeline(@Valid @RequestBody PipelineConfigRequest pipelineConfigRequest) {
        // 第一步，事务之外：触发源和各个 Job 的 Plugin 自己的校验，可能包含远程调用。
        triggerOriginPreparer.validateBeforeCreate(pipelineConfigRequest);
        pluginConfigPreparer.validateBeforeCreate(pipelineConfigRequest);
        // 第二步，创建流水线的事务：只读写流水线服务自己的数据库。
        return pipelineConfig.createPipeline(pipelineConfigRequest);
    }

    @RequestMapping(value = "/pipeline", method = RequestMethod.GET)
    public PipelineConfigResponse GetPipeline(@RequestParam String uuid) {
        return pipelineConfig.getPipelineConfigByUUID(uuid);
    }
}
