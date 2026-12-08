package firefly.service.triggerorigin;

import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.PipelineConfigDto;
import firefly.bean.vo.request.PipelineBuildRequest;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.TriggerOrigin;
import firefly.service.pipelinebuild.IPipelineBuildService;
import firefly.service.pipelineconfig.IPipelineConfigService;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 创建流水线和手动执行的"第一步"：在数据库事务开始之前，让触发源完成需要远程调用的工作。
 *
 * <p>createPipeline() 和 triggerPipeline() 各在一个事务里完成，远程调用不能放进去：事务会一直
 * 占着数据库连接等对方响应。所以两个接口都分成两步，由 Controller 先调用这里，再进入原有的事务。
 *
 * <p>这个类有意不加 {@code @Transactional}，它的调用方（Controller）也没有事务。这里对数据库只有
 * 一次读取流水线配置的短读取，读完就释放连接。
 */
@Component
public class TriggerOriginPreparer {

    private final Map<TriggerOrigin, ITriggerOrigin> triggerOrigins;
    private final IPipelineConfigService pipelineConfigService;
    private final IPipelineBuildService pipelineBuildService;

    public TriggerOriginPreparer(
        List<ITriggerOrigin> triggerOrigins,
        IPipelineConfigService pipelineConfigService,
        IPipelineBuildService pipelineBuildService) {
        Map<TriggerOrigin, ITriggerOrigin> map = new EnumMap<>(TriggerOrigin.class);
        for (ITriggerOrigin triggerOrigin : triggerOrigins) {
            map.put(triggerOrigin.getTriggerOrigin(), triggerOrigin);
        }
        this.triggerOrigins = map;
        this.pipelineConfigService = pipelineConfigService;
        this.pipelineBuildService = pipelineBuildService;
    }

    /** 创建流水线的事务开始之前调用。校验不通过时抛出异常，流水线不会被创建。 */
    public void validateBeforeCreate(PipelineConfigRequest pipelineConfigRequest) {
        triggerOrigin(pipelineConfigRequest.getTriggerOrigin())
            .validateBeforeCreate(pipelineConfigRequest);
    }

    /**
     * 建单事务开始之前调用。返回的 PipelineBuildDto 带着触发源取回的信息，交给 triggerPipeline()。
     *
     * <p>失败时抛出异常；这时还没有开始建单，不会留下 Pipeline Build、Stage Build、Job Build 或
     * 触发记录。
     */
    public PipelineBuildDto prepareTrigger(PipelineBuildRequest pipelineBuildRequest) {
        Long pipelineID = pipelineBuildRequest.getPipelineId();
        PipelineConfigDto pipelineConfig =
            pipelineConfigService.getPipelineConfigDtoByID(pipelineID);
        if (pipelineConfig == null) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND, "Pipeline was not found: " + pipelineID);
        }
        // 触发源以流水线配置为准。不一致的请求在这里就拒绝，而不是带着错的触发源进入建单事务。
        TriggerOrigin requested = pipelineBuildRequest.getTriggerOrigin();
        if (!requested.name().equals(pipelineConfig.getTriggerOrigin())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "triggerOrigin does not match the pipeline: expected "
                    + pipelineConfig.getTriggerOrigin()
                    + ", actual "
                    + requested);
        }

        PipelineBuildDto pipelineBuildDto =
            pipelineBuildService.parsePipelineBuildRequest(pipelineBuildRequest);
        triggerOrigin(requested).prepareTrigger(pipelineBuildDto);
        return pipelineBuildDto;
    }

    private ITriggerOrigin triggerOrigin(TriggerOrigin origin) {
        ITriggerOrigin triggerOrigin = triggerOrigins.get(origin);
        if (triggerOrigin == null) {
            throw new IllegalStateException("Unsupported trigger origin: " + origin);
        }
        return triggerOrigin;
    }
}
