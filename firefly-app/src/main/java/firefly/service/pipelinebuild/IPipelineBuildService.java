package firefly.service.pipelinebuild;

import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.message.BaseMessage;
import firefly.bean.vo.request.PipelineBuildRequest;
import firefly.bean.vo.response.PipelineRetryResponse;
import firefly.constant.BuildStatus;

public interface IPipelineBuildService {

    Boolean updatePipelineBuildStatus(
        Long pipelineBuildID, BuildStatus status, Integer executionAttempt);

    Long savePipelineBuild(PipelineBuildDto pipelineBuildDto);

    PipelineBuildDto getPipelineBuild(Long pipelineBuildID);

    PipelineBuildDto parsePipelineBuildRequest(PipelineBuildRequest pipelineBuildRequest);

    /**
     * 建单、写触发记录和 Outbox，全部在一个事务里。
     *
     * <p>传进来的 PipelineBuildDto 已经在事务之外准备好（见 TriggerOriginPreparer）：触发源需要
     * 向别的服务取回的信息都在里面，这个方法只读写流水线服务自己的数据库。
     */
    Long triggerPipeline(PipelineBuildDto pipelineBuildDto);

    PipelineRetryResponse retryPipeline(Long pipelineBuildID);

    Long buildPipeline(PipelineBuildDto pipelineBuildDto);

    BaseMessage buildMessage(PipelineBuildDto pipelineBuildDto, Long pipelineBuildID);
}
