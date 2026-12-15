package firefly.controller.pipelinebuild;

import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.vo.request.PipelineBuildRequest;
import firefly.bean.vo.response.PipelineRetryResponse;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.triggerorigin.TriggerOriginPreparer;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PipelineBuildController {

    @Autowired
    private IPipelineBuildService pipelineBuildService;

    @Autowired
    private TriggerOriginPreparer triggerOriginPreparer;

    @RequestMapping(value = "/manual_trigger/pipeline", method = RequestMethod.POST)
    public Long TriggerPipeline(@Valid @RequestBody PipelineBuildRequest pipelineBuildRequest) {
        // 第一步，事务之外：核对请求，并让触发源取回本次触发需要的信息（可能是远程调用）。
        PipelineBuildDto pipelineBuildDto =
            triggerOriginPreparer.prepareTrigger(pipelineBuildRequest);
        // 第二步，建单事务：只读写流水线服务自己的数据库。
        return pipelineBuildService.triggerPipeline(pipelineBuildDto);
    }

    @PostMapping("/pipeline-builds/{pipelineBuildID}/retry")
    public PipelineRetryResponse retryPipeline(@PathVariable Long pipelineBuildID) {
        return pipelineBuildService.retryPipeline(pipelineBuildID);
    }
}
