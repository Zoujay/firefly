package firefly.service.triggerorigin.impl;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.dao.ArtifactTriggerConfigDao;
import firefly.artifact.dto.ArtifactRepositoryInfo;
import firefly.artifact.dto.SelectedArtifactInfo;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactTriggerConfigEntity;
import firefly.artifact.service.PipelineArtifactService;
import firefly.artifact.support.ArtifactNames;
import firefly.bean.dto.ArtifactTriggerOriginDto;
import firefly.bean.dto.BaseTriggerOriginDto;
import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.message.ArtifactMessageEntity;
import firefly.bean.dto.message.BaseMessage;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;
import firefly.service.triggerorigin.ITriggerOrigin;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Iterator;

/**
 * ARTIFACT 触发源：流水线创建时选定一个制品库，每次手动执行时在这个制品库里选一个制品。
 *
 * <p>这个类有意不加 {@code @Transactional}。validateBeforeCreate() 和 prepareTrigger() 要调用制品库
 * 服务，必须在事务之外执行；saveTriggerOrigin() 和 buildMessage() 只读写流水线服务自己的数据库，
 * 由调用方的事务（创建流水线、建单）包着。
 */
@Service
public class ArtifactTriggerOriginServiceImpl implements ITriggerOrigin {

    private static final String REPOSITORY_ID = "repositoryId";
    private static final String UPLOAD_NAME = "uploadName";
    private static final String ARTIFACT_NAME = "artifactName";

    private final ArtifactServiceClient artifactServiceClient;
    private final PipelineArtifactService pipelineArtifactService;
    private final ArtifactTriggerConfigDao triggerConfigDao;
    private final Clock clock;

    public ArtifactTriggerOriginServiceImpl(
        ArtifactServiceClient artifactServiceClient,
        PipelineArtifactService pipelineArtifactService,
        ArtifactTriggerConfigDao triggerConfigDao,
        Clock clock) {
        this.artifactServiceClient = artifactServiceClient;
        this.pipelineArtifactService = pipelineArtifactService;
        this.triggerConfigDao = triggerConfigDao;
        this.clock = clock;
    }

    @Override
    public TriggerOrigin getTriggerOrigin() {
        return TriggerOrigin.ARTIFACT;
    }

    @Override
    public BaseTriggerOriginDto parseTriggerOrigin(JsonNode originInfo) {
        return parseOriginInfo(originInfo);
    }

    /**
     * 创建流水线的第一步，事务之外：校验 originInfo，并向制品库服务确认制品库存在且可用。
     *
     * <p>不要求此时已有这个上传名的制品。branchPattern 对这个触发源不适用，不看它。
     */
    @Override
    public void validateBeforeCreate(PipelineConfigRequest pipelineConfigRequest) {
        ArtifactTriggerOriginDto origin = parseOriginInfo(pipelineConfigRequest.getOriginInfo());
        if (pipelineConfigRequest.getTriggerModel() != TriggerModel.MANUAL) {
            throw new ArtifactException(
                HttpStatus.BAD_REQUEST,
                ArtifactErrorCodes.AUTOMATIC_TRIGGER_UNSUPPORTED,
                "A pipeline triggered by an artifact repository must use the MANUAL trigger"
                    + " model: an artifact is selected each time it runs");
        }
        ArtifactRepositoryInfo repository =
            artifactServiceClient.getRepository(origin.getRepositoryId());
        if (!repository.isActive()) {
            throw repositoryNotFound();
        }
    }

    /**
     * 创建流水线的第二步，在创建流水线的事务里：只把制品库和上传名写入 artifact_trigger_config，
     * 不再访问制品库服务。
     */
    @Override
    public Long saveTriggerOrigin(JsonNode originInfo, Long pipelineID) {
        ArtifactTriggerOriginDto origin = parseOriginInfo(originInfo);
        LocalDateTime now =
            LocalDateTime.ofInstant(
                clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        ArtifactTriggerConfigEntity config =
            new ArtifactTriggerConfigEntity()
                .setPipelineId(pipelineID)
                .setRepositoryId(origin.getRepositoryId())
                .setUploadName(origin.getUploadName())
                .setCreatedAt(now)
                .setUpdatedAt(now);
        return triggerConfigDao.save(config).getId();
    }

    /**
     * 手动执行的第一步，事务之外：校验 triggerInput，再让制品库服务核对所选制品并返回它此刻的
     * 信息。结果放进 triggerContext 带进建单事务。
     *
     * <p>这一步不调用 TOS：对象是否还在，到部署时才核对。
     */
    @Override
    public void prepareTrigger(PipelineBuildDto pipelineBuildDto) {
        String artifactName = parseTriggerInput(pipelineBuildDto.getTriggerInput());
        SelectedArtifactInfo selected =
            pipelineArtifactService.select(pipelineBuildDto.getPipelineID(), artifactName);
        pipelineBuildDto.setTriggerContext(selected);
    }

    /**
     * 手动执行的第二步，在建单事务里：把第一步取回的所选制品放进触发消息，交给 ArtifactTrigger
     * 写成快照。这里不访问制品库服务。
     */
    @Override
    public BaseMessage buildMessage(PipelineBuildDto pipelineBuildDto, Long pipelineBuildID) {
        if (!(pipelineBuildDto.getTriggerContext() instanceof SelectedArtifactInfo selected)) {
            // 没有经过 prepareTrigger() 就进了建单事务。宁可让这次建单回滚，也不建一个没有制品的
            // 构建。
            throw new IllegalStateException(
                "The selected artifact was not prepared before the build transaction: pipelineID="
                    + pipelineBuildDto.getPipelineID());
        }
        ArtifactMessageEntity message =
            new ArtifactMessageEntity()
                .setRepositoryId(selected.repository().id())
                .setRepositoryName(selected.repository().name())
                .setArtifactName(selected.artifactName())
                .setUploadName(selected.uploadName())
                .setVersion(selected.version())
                .setExtension(selected.extension())
                .setSnapshot(selected.snapshot())
                .setSizeBytes(selected.sizeBytes())
                .setSha256(selected.sha256())
                .setUploadedAt(selected.uploadedAt());
        message
            .setTriggerOrigin(TriggerOrigin.ARTIFACT)
            .setPipelineBuildID(pipelineBuildID)
            .setPipelineID(pipelineBuildDto.getPipelineID())
            .setExecutionAttempt(pipelineBuildDto.getExecutionAttempt());
        return message;
    }

    /**
     * 校验创建流水线时的 originInfo：repositoryId 必填；uploadName 可选，提供时必须符合上传名的
     * 长度和字符集要求。这一步不访问数据库和制品库服务。
     */
    static ArtifactTriggerOriginDto parseOriginInfo(JsonNode originInfo) {
        if (originInfo == null || !originInfo.isObject()) {
            throw repositoryInvalid("originInfo must be an object that contains repositoryId");
        }
        JsonNode repositoryId = originInfo.get(REPOSITORY_ID);
        if (isMissing(repositoryId)) {
            throw repositoryInvalid("originInfo.repositoryId is required");
        }
        if (!repositoryId.isTextual()) {
            throw repositoryInvalid("originInfo.repositoryId must be a string");
        }
        if (!ArtifactNames.isRepositoryId(repositoryId.asText())) {
            // 这样的值不可能是某个制品库的标识，不必去问制品库服务。
            throw repositoryNotFound();
        }

        String uploadName = "";
        JsonNode uploadNameNode = originInfo.get(UPLOAD_NAME);
        if (uploadNameNode != null && !uploadNameNode.isNull()) {
            if (!uploadNameNode.isTextual()) {
                throw uploadNameInvalid();
            }
            uploadName = uploadNameNode.asText();
            // 空字符串和不提供一样，表示不限定上传名。
            if (!uploadName.isEmpty() && !ArtifactNames.isUploadName(uploadName)) {
                throw uploadNameInvalid();
            }
        }
        return new ArtifactTriggerOriginDto(repositoryId.asText(), uploadName);
    }

    /**
     * 校验手动执行时的 triggerInput，返回所选的制品名。
     *
     * <p>必须有 artifactName，并且没有别的字段：制品只在流水线创建时选定的制品库里查找，客户端
     * 不能指定制品库，也不能提交大小或 SHA-256。这一步不访问数据库和制品库服务。
     */
    static String parseTriggerInput(JsonNode triggerInput) {
        if (triggerInput == null || triggerInput.isNull()) {
            throw selectionRequired("triggerInput.artifactName is required");
        }
        if (!triggerInput.isObject()) {
            throw selectionInvalid("triggerInput must be an object that contains artifactName");
        }
        JsonNode artifactName = triggerInput.get(ARTIFACT_NAME);
        if (isMissing(artifactName)) {
            throw selectionRequired("triggerInput.artifactName is required");
        }
        Iterator<String> fieldNames = triggerInput.fieldNames();
        while (fieldNames.hasNext()) {
            String fieldName = fieldNames.next();
            if (!ARTIFACT_NAME.equals(fieldName)) {
                throw selectionInvalid(
                    "triggerInput must contain artifactName only: the artifact is always"
                        + " looked up in the repository chosen when the pipeline was created");
            }
        }
        if (!artifactName.isTextual()) {
            throw selectionInvalid("triggerInput.artifactName must be a string");
        }
        if (!ArtifactNames.isArtifactName(artifactName.asText())) {
            // 这样的名称不可能是一个制品，不必去问制品库服务。
            throw new ArtifactException(
                HttpStatus.NOT_FOUND,
                ArtifactErrorCodes.NOT_FOUND,
                "Artifact was not found in the repository of this pipeline");
        }
        return artifactName.asText();
    }

    /** 字段没有提供、是 null，或者是空白字符串。 */
    private static boolean isMissing(JsonNode value) {
        return value == null
            || value.isNull()
            || value.isMissingNode()
            || (value.isTextual() && value.asText().isBlank());
    }

    private static ArtifactException repositoryInvalid(String message) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST, ArtifactErrorCodes.REPOSITORY_INVALID, message);
    }

    private static ArtifactException repositoryNotFound() {
        return new ArtifactException(
            HttpStatus.NOT_FOUND,
            ArtifactErrorCodes.REPOSITORY_NOT_FOUND,
            "Artifact repository was not found");
    }

    private static ArtifactException uploadNameInvalid() {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST,
            ArtifactErrorCodes.NAME_INVALID,
            "originInfo.uploadName must be 1-128 characters of [A-Za-z0-9._-], start with a"
                + " letter or digit and must not contain '..'");
    }

    private static ArtifactException selectionRequired(String message) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST, ArtifactErrorCodes.SELECTION_REQUIRED, message);
    }

    private static ArtifactException selectionInvalid(String message) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST, ArtifactErrorCodes.SELECTION_INVALID, message);
    }
}
