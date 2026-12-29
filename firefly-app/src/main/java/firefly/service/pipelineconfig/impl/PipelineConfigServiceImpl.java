package firefly.service.pipelineconfig.impl;

import firefly.bean.dto.JobConfigDto;
import firefly.bean.dto.JobRelationDto;
import firefly.bean.dto.PipelineConfigDto;
import firefly.bean.dto.StageConfigDto;
import firefly.bean.vo.request.JobConfigRequest;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.bean.vo.request.StageConfigRequest;
import firefly.bean.vo.response.JobConfigResponse;
import firefly.bean.vo.response.PipelineConfigResponse;
import firefly.bean.vo.response.StageConfigResponse;
import firefly.constant.PluginType;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.dao.jobconfig.IJobConfigDao;
import firefly.dao.pipelineconfig.IPipelineConfigDao;
import firefly.model.job.JobModel;
import firefly.model.pipeline.PipelineModel;
import firefly.service.jobconfig.IJobRelationService;
import firefly.service.jobconfig.impl.JobConfigServiceServiceImpl;
import firefly.service.pipelineconfig.IPipelineConfigService;
import firefly.service.pluginconfig.IPluginConfig;
import firefly.service.pluginparser.PluginServiceParser;
import firefly.service.stageconfig.impl.StageConfigServiceServiceImpl;
import firefly.service.triggerorigin.OriginCenter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@Transactional
public class PipelineConfigServiceImpl implements IPipelineConfigService {

    @Autowired
    private IPipelineConfigDao pipelineConfigDao;

    @Autowired
    private IJobConfigDao jobConfigDao;

    @Autowired
    private StageConfigServiceServiceImpl stageConfigServiceImpl;

    @Autowired
    private JobConfigServiceServiceImpl jobConfigService;

    @Autowired
    private IJobRelationService jobRelationService;

    @Override
    @Transactional
    public String createPipeline(PipelineConfigRequest pipelineConfigRequest) {
        if (pipelineConfigRequest.getTriggerOrigin() == TriggerOrigin.GITHUB
            && pipelineConfigRequest.getTriggerModel() == TriggerModel.AUTOMATIC
            && (pipelineConfigRequest.getBranchPattern() == null
            || pipelineConfigRequest.getBranchPattern().isBlank())) {
            throw new IllegalArgumentException(
                "branchPattern is required for automatic GitHub pipelines");
        }
        PipelineModel pipelineModel = this.assemblePipelineModel(pipelineConfigRequest, -1L);
        pipelineConfigDao.save(pipelineModel);
        Long pipelineId = pipelineModel.getId();

        // 保存来源信息
        Long originID =
            OriginCenter.TriggerOriginMap.get(pipelineModel.getTriggerOrigin())
                .saveTriggerOrigin(pipelineConfigRequest.getOriginInfo(), pipelineId);
        pipelineModel.setOriginID(originID);
        pipelineConfigDao.save(pipelineModel);
        List<StageConfigRequest> stageConfigs = pipelineConfigRequest.getStageConfigs();
        for (int stageOrder = 0; stageOrder < stageConfigs.size(); stageOrder++) {
            StageConfigRequest stageConfigRequest = stageConfigs.get(stageOrder);
            StageConfigDto stageConfigDto =
                stageConfigServiceImpl.createStage(stageConfigRequest, pipelineId, stageOrder);
            List<List<JobConfigRequest>> jobs = stageConfigRequest.getJobConfigs();
            for (List<JobConfigRequest> jobList : jobs) {
                List<JobModel> jobModels = new ArrayList<>();
                for (JobConfigRequest job : jobList) {
                    JobModel jobModel =
                        jobConfigService.assembleJobModel(job, stageConfigDto.getId(), 0L);
                    jobConfigDao.save(jobModel);
                    PluginType type = job.getPluginType();
                    IPluginConfig pluginConfigService = PluginServiceParser.PLUGIN_MAP.get(type);
                    Long pluginID =
                        pluginConfigService.savePlugin(job.getPluginRaw(), jobModel.getId());
                    jobModel.setPluginID(pluginID);
                    jobConfigDao.save(jobModel);
                    jobModels.add(jobModel);
                }
                for (int i = 0; i < jobModels.size(); i++) {
                    JobModel jobModel = jobModels.get(i);
                    Long nextJobID = 0L;
                    Long preJobID = 0L;
                    Boolean isHead = false;
                    if (i < jobModels.size() - 1) {
                        nextJobID = jobModels.get(i + 1).getId();
                    }
                    if (i > 0) {
                        preJobID = jobModels.get(i - 1).getId();
                    }
                    if (i == 0) {
                        isHead = true;
                    }
                    JobRelationDto jobRelationDto =
                        assembleJobRelationDto(
                            jobModel.getId(),
                            pipelineId,
                            stageConfigDto.getId(),
                            nextJobID,
                            preJobID,
                            isHead);
                    jobRelationService.saveJobRelation(jobRelationDto);
                }
            }
        }
        return pipelineConfigRequest.getUuid();
    }

    @Override
    public PipelineConfigResponse getPipelineConfigByUUID(String pipelineUUID) {
        PipelineModel pipelineModel =
            pipelineConfigDao.getPipelineConfigByPipelineUUID(pipelineUUID);
        if (pipelineModel == null) {
            return null;
        }
        PipelineConfigDto pipelineConfigDto = this.assemblePipelineConfigDto(pipelineModel);
        return this.assemblePipelineConfigResponse(
            pipelineConfigDto, this.getStageConfigResponses(pipelineModel.getId()));
    }

    /**
     * 创建时 Job 是一条链一条链地插入的，所以链头 Job 的 ID 从小到大就是创建请求里链的顺序。查链头的
     * 语句没有 ORDER BY，这里自己排序。
     */
    @Override
    public List<StageConfigResponse> getStageConfigResponses(Long pipelineID) {
        List<StageConfigDto> stageConfigDtos =
            stageConfigServiceImpl.getStageConfigsByPipelineID(pipelineID);
        List<StageConfigResponse> stageConfigResponses = new ArrayList<>();
        for (StageConfigDto stageDto : stageConfigDtos) {
            Long stageID = stageDto.getId();
            List<JobRelationDto> headJobRelationDtos =
                jobRelationService.getAllHeadJobRelationByStageID(stageID).stream()
                    .sorted(Comparator.comparing(JobRelationDto::getJobID))
                    .toList();
            List<JobRelationDto> allJobRelations =
                jobRelationService.getAllJobRelationByStageID(stageID);
            Map<Long, JobRelationDto> jobRelationMap = new HashMap<>();
            for (JobRelationDto jobRelationDto : allJobRelations) {
                jobRelationMap.put(jobRelationDto.getJobID(), jobRelationDto);
            }

            List<List<JobConfigResponse>> jobConfigResponses = new ArrayList<>();
            for (JobRelationDto jobRelationDto : headJobRelationDtos) {
                List<JobConfigResponse> parallelJobConfigDtos = new ArrayList<>();
                Long currentJobID = jobRelationDto.getJobID();
                Long nextJobID = jobRelationDto.getNextJobID();
                JobConfigDto currentJob = jobConfigService.getJobConfigByID(currentJobID);
                JobConfigResponse currentJobResponse =
                    jobConfigService.assembleJobConfigResponse(currentJob);
                parallelJobConfigDtos.add(currentJobResponse);
                while (jobRelationMap.containsKey(nextJobID)) {
                    JobRelationDto nextRelationDto = jobRelationMap.get(nextJobID);
                    currentJobID = nextRelationDto.getJobID();
                    if (currentJobID == null || currentJobID == 0L) {
                        break;
                    }
                    JobConfigDto next = jobConfigService.getJobConfigByID(currentJobID);
                    JobConfigResponse nextOne = jobConfigService.assembleJobConfigResponse(next);
                    parallelJobConfigDtos.add(nextOne);
                    nextJobID = nextRelationDto.getNextJobID();
                }
                jobConfigResponses.add(parallelJobConfigDtos);
            }
            StageConfigResponse stageConfigResponse =
                stageConfigServiceImpl.assembleConfigResponse(stageDto, jobConfigResponses);
            stageConfigResponses.add(stageConfigResponse);
        }
        return stageConfigResponses;
    }

    @Override
    public PipelineConfigDto getPipelineConfigDtoByID(Long pipelineID) {
        Optional<PipelineModel> pipelineModel = pipelineConfigDao.findById(pipelineID);
        return pipelineModel.map(this::assemblePipelineConfigDto).orElse(null);
    }

    @Override
    public PipelineConfigDto assemblePipelineConfigDto(PipelineModel pipelineModel) {
        PipelineConfigDto pipelineConfigDto = new PipelineConfigDto();
        pipelineConfigDto.setUuid(pipelineModel.getPipelineUUID());
        pipelineConfigDto.setId(pipelineModel.getId());
        pipelineConfigDto.setTriggerMode(pipelineModel.getTriggerMode().name());
        pipelineConfigDto.setTriggerMatch(pipelineModel.getTriggerMatch().name());
        pipelineConfigDto.setName(pipelineModel.getPipelineName());
        pipelineConfigDto.setTriggerOrigin(pipelineModel.getTriggerOrigin().name());
        pipelineConfigDto.setBranchPattern(pipelineModel.getBranchPattern());
        return pipelineConfigDto;
    }

    @Override
    public PipelineConfigResponse assemblePipelineConfigResponse(
        PipelineConfigDto pipelineConfigDto, List<StageConfigResponse> stageConfigResponses) {
        PipelineConfigResponse pipelineConfigResponse = new PipelineConfigResponse();
        pipelineConfigResponse.setId(pipelineConfigDto.getId());
        pipelineConfigResponse.setUuid(pipelineConfigDto.getUuid());
        pipelineConfigResponse.setName(pipelineConfigDto.getName());
        pipelineConfigResponse.setTriggerMode(pipelineConfigDto.getTriggerMode());
        pipelineConfigResponse.setTriggerMatch(pipelineConfigDto.getTriggerMatch());
        pipelineConfigResponse.setStageConfigs(stageConfigResponses);
        pipelineConfigResponse.setTriggerOrigin(pipelineConfigDto.getTriggerOrigin());
        pipelineConfigResponse.setBranchPattern(pipelineConfigDto.getBranchPattern());

        return pipelineConfigResponse;
    }

    @Override
    public PipelineModel assemblePipelineModel(PipelineConfigRequest request, Long originID) {
        PipelineModel pipelineModel = new PipelineModel();
        pipelineModel.setPipelineUUID(request.getUuid());
        pipelineModel.setPipelineName(request.getName());
        pipelineModel.setTriggerMode(request.getTriggerModel());
        pipelineModel.setTriggerMatch(request.getTriggerMatch());
        pipelineModel.setTriggerOrigin(request.getTriggerOrigin());
        pipelineModel.setOriginID(originID);
        // 只有 GitHub 自动触发的 Pipeline 必须带 branchPattern，其余的可以不带。
        // branch_pattern 列不允许为 NULL，所以没有带时保存为空字符串。
        pipelineModel.setBranchPattern(Objects.requireNonNullElse(request.getBranchPattern(), ""));
        return pipelineModel;
    }

    private JobRelationDto assembleJobRelationDto(
        Long jobID,
        Long pipelineID,
        Long stageID,
        Long nextJobID,
        Long previousJobID,
        Boolean isHeadJob) {
        JobRelationDto jobRelationDto = new JobRelationDto();
        jobRelationDto
            .setJobID(jobID)
            .setPipelineID(pipelineID)
            .setStageID(stageID)
            .setNextJobID(nextJobID)
            .setPreviousJobID(previousJobID)
            .setIsHeadJob(isHeadJob);
        return jobRelationDto;
    }
}
