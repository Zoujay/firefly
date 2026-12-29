package firefly.volcano.service;

import firefly.artifact.service.ArtifactDeliveryService;
import firefly.dao.jobconfig.IJobConfigDao;
import firefly.dao.pipelinebuild.IPipelineBuildDao;
import firefly.model.job.JobModel;
import firefly.model.pipeline.PipelineBuild;
import firefly.volcano.dao.VolcanoDeployBuildDao;
import firefly.volcano.dao.VolcanoDeployConfigDao;
import firefly.volcano.dto.VolcanoDeploymentsResponse;
import firefly.volcano.dto.VolcanoDeploymentsResponse.Artifact;
import firefly.volcano.dto.VolcanoDeploymentsResponse.Deployment;
import firefly.volcano.exception.VolcanoErrorCodes;
import firefly.volcano.exception.VolcanoException;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 查询一次构建的部署结果。只读数据库，不调用火山接口和制品库服务。 */
@Service
public class VolcanoDeploymentQueryService {

    private final VolcanoDeployBuildDao buildDao;
    private final VolcanoDeployConfigDao configDao;
    private final IPipelineBuildDao pipelineBuildDao;
    private final IJobConfigDao jobConfigDao;
    private final ArtifactDeliveryService artifactDeliveryService;

    public VolcanoDeploymentQueryService(
        VolcanoDeployBuildDao buildDao,
        VolcanoDeployConfigDao configDao,
        IPipelineBuildDao pipelineBuildDao,
        IJobConfigDao jobConfigDao,
        ArtifactDeliveryService artifactDeliveryService) {
        this.buildDao = buildDao;
        this.configDao = configDao;
        this.pipelineBuildDao = pipelineBuildDao;
        this.jobConfigDao = jobConfigDao;
        this.artifactDeliveryService = artifactDeliveryService;
    }

    /** 没有部署记录时（构建不存在，或者流水线里没有部署 Job）返回 404。 */
    @Transactional(readOnly = true)
    public VolcanoDeploymentsResponse getDeployments(Long pipelineBuildId) {
        Optional<PipelineBuild> pipelineBuild = pipelineBuildDao.findById(pipelineBuildId);
        List<Deployment> deployments = findDeployments(pipelineBuildId);
        if (pipelineBuild.isEmpty() || deployments.isEmpty()) {
            throw new VolcanoException(
                HttpStatus.NOT_FOUND,
                VolcanoErrorCodes.DEPLOYMENT_NOT_FOUND,
                "Pipeline build has no deployment: " + pipelineBuildId);
        }
        return new VolcanoDeploymentsResponse(
            pipelineBuildId,
            pipelineBuild.get().getPipelineStatus(),
            pipelineBuild.get().getExecutionAttempt(),
            artifactDeliveryService
                .findSelectedArtifact(pipelineBuildId)
                .map(Artifact::from)
                .orElse(null),
            deployments);
    }

    /**
     * 一次构建的部署记录：每个部署 Job 每次尝试一条，按 jobBuildId 从小到大、尝试从大到小排列，所以
     * 每个 Job 的第一条是当前的。构建不存在或者没有部署 Job 时是空列表，不抛异常；执行详情接口也用它。
     */
    @Transactional(readOnly = true)
    public List<Deployment> findDeployments(Long pipelineBuildId) {
        List<VolcanoDeployBuildEntity> builds =
            buildDao.findByPipelineBuildIdOrderByJobBuildIdAscExecutionAttemptDesc(
                pipelineBuildId);
        if (builds.isEmpty()) {
            return List.of();
        }

        Map<Long, VolcanoDeployConfigEntity> configs =
            configDao
                .findAllById(
                    builds.stream().map(VolcanoDeployBuildEntity::getPluginId).distinct().toList())
                .stream()
                .collect(
                    Collectors.toMap(VolcanoDeployConfigEntity::getId, Function.identity()));
        Map<Long, String> jobNames =
            jobConfigDao
                .findAllById(
                    configs.values().stream()
                        .map(VolcanoDeployConfigEntity::getJobConfigId)
                        .toList())
                .stream()
                .collect(Collectors.toMap(JobModel::getId, JobModel::getJobName));

        return builds.stream()
            .map(
                build -> {
                    VolcanoDeployConfigEntity config = configs.get(build.getPluginId());
                    return Deployment.from(build, config, jobNames.get(config.getJobConfigId()));
                })
            .toList();
    }
}
