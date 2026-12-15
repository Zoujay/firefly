package firefly.service.triggerorigin.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.client.ArtifactServiceClient;
import firefly.artifact.dao.ArtifactTriggerConfigDao;
import firefly.artifact.dto.ArtifactRepositoryInfo;
import firefly.artifact.dto.ArtifactRepositoryRef;
import firefly.artifact.dto.SelectedArtifactInfo;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactTriggerConfigEntity;
import firefly.artifact.service.PipelineArtifactService;
import firefly.bean.dto.ArtifactTriggerOriginDto;
import firefly.bean.dto.PipelineBuildDto;
import firefly.bean.dto.message.ArtifactMessageEntity;
import firefly.bean.dto.message.BaseMessage;
import firefly.bean.vo.request.PipelineConfigRequest;
import firefly.constant.TriggerModel;
import firefly.constant.TriggerOrigin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@ExtendWith(MockitoExtension.class)
class ArtifactTriggerOriginServiceImplTests {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REPOSITORY_ID = "0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80";
    private static final String SHA256 = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-12-08T08:00:00.123456789Z");

    @Mock
    private ArtifactServiceClient artifactServiceClient;

    @Mock
    private PipelineArtifactService pipelineArtifactService;

    @Mock
    private ArtifactTriggerConfigDao triggerConfigDao;

    private ArtifactTriggerOriginServiceImpl triggerOrigin;

    @BeforeEach
    void setUp() {
        triggerOrigin =
            new ArtifactTriggerOriginServiceImpl(
                artifactServiceClient,
                pipelineArtifactService,
                triggerConfigDao,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void isTheArtifactTriggerOrigin() {
        assertEquals(TriggerOrigin.ARTIFACT, triggerOrigin.getTriggerOrigin());
    }

    // ---- triggerInput：手动执行时提交的所选制品 ----

    @ParameterizedTest
    @ValueSource(
        strings = {
            "{\"artifactName\": \"order-service-1.8.2.jar\"}",
            "{\"artifactName\": \"order-service-1.9.0-SNAPSHOT.jar\"}",
            "{\"artifactName\": \"gateway-0.4.0\"}",
            "{\"artifactName\": \"report-job-1.0.0.tar.gz\"}",
            "{\"artifactName\": \"a\"}"
        })
    void acceptsATriggerInputThatOnlyNamesAnArtifact(String triggerInput) {
        JsonNode node = json(triggerInput);

        assertEquals(
            node.get("artifactName").asText(),
            ArtifactTriggerOriginServiceImpl.parseTriggerInput(node));
    }

    @Test
    void acceptsAnArtifactNameOfTheMaximumLength() {
        String name = "a".repeat(255);

        assertEquals(
            name,
            ArtifactTriggerOriginServiceImpl.parseTriggerInput(
                JSON.createObjectNode().put("artifactName", name)));
    }

    /** 每次执行都必须选中一个制品。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "null",
            "{}",
            "{\"artifactName\": null}",
            "{\"artifactName\": \"\"}",
            "{\"artifactName\": \"   \"}",
            "{\"repositoryId\": \"another-repository\"}",
            "{\"artifactname\": \"order-service-1.8.2.jar\"}"
        })
    void requiresAnArtifactNameInTheTriggerInput(String triggerInput) {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_SELECTION_REQUIRED",
            () -> ArtifactTriggerOriginServiceImpl.parseTriggerInput(json(triggerInput)));
    }

    @Test
    void requiresATriggerInput() {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_SELECTION_REQUIRED",
            () -> ArtifactTriggerOriginServiceImpl.parseTriggerInput(null));
    }

    /**
     * triggerInput 只有 artifactName 一个字段：客户端指定不了制品库，也不能提交大小或 SHA-256。
     */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"repositoryId\": \"another\"}",
            "{\"repositoryId\": \"another\", \"artifactName\": \"order-service-1.8.2.jar\"}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"sha256\": \"abc\"}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"sizeBytes\": 1}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"uploadName\": \"other\"}",
            "{\"artifactName\": \"order-service-1.8.2.jar\", \"extra\": null}",
            "{\"artifactName\": 42}",
            "{\"artifactName\": true}",
            "{\"artifactName\": [\"order-service-1.8.2.jar\"]}",
            "{\"artifactName\": {\"name\": \"order-service-1.8.2.jar\"}}",
            "\"order-service-1.8.2.jar\"",
            "[\"order-service-1.8.2.jar\"]",
            "42"
        })
    void rejectsATriggerInputWithAnythingButTheArtifactName(String triggerInput) {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_SELECTION_INVALID",
            () -> ArtifactTriggerOriginServiceImpl.parseTriggerInput(json(triggerInput)));
    }

    /** 这样的名称不可能是一个制品，不必去问制品库服务，也不会被拼进请求路径。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "../etc/passwd",
            "demo/order-service-1.8.2.jar",
            "order-service..jar",
            ".hidden-1.0.jar",
            "-order-service-1.8.2.jar",
            "order service-1.8.2.jar",
            "order-service-1.8.2.jar?limit=1",
            "order-service-1.8.2.jar#x",
            "order%2Fservice-1.8.2.jar",
            "订单服务-1.8.2.jar"
        })
    void anArtifactNameThatCannotExistIsNotFound(String artifactName) {
        assertRejected(
            HttpStatus.NOT_FOUND,
            "ARTIFACT_NOT_FOUND",
            () ->
                ArtifactTriggerOriginServiceImpl.parseTriggerInput(
                    JSON.createObjectNode().put("artifactName", artifactName)));
    }

    @Test
    void anArtifactNameLongerThanTheMaximumIsNotFound() {
        assertRejected(
            HttpStatus.NOT_FOUND,
            "ARTIFACT_NOT_FOUND",
            () ->
                ArtifactTriggerOriginServiceImpl.parseTriggerInput(
                    JSON.createObjectNode().put("artifactName", "a".repeat(256))));
    }

    // ---- prepareTrigger：建单事务开始之前 ----

    @Test
    void prepareTriggerKeepsTheSelectedArtifactForTheBuildTransaction() {
        SelectedArtifactInfo selected = selectedArtifact();
        when(pipelineArtifactService.select(1001L, "order-service-1.8.2.jar"))
            .thenReturn(selected);
        PipelineBuildDto pipelineBuildDto =
            new PipelineBuildDto()
                .setPipelineID(1001L)
                .setTriggerInput(json("{\"artifactName\": \"order-service-1.8.2.jar\"}"));

        triggerOrigin.prepareTrigger(pipelineBuildDto);

        assertSame(selected, pipelineBuildDto.getTriggerContext());
    }

    @Test
    void prepareTriggerDoesNotAskTheArtifactServiceAboutAnInvalidSelection() {
        PipelineBuildDto pipelineBuildDto =
            new PipelineBuildDto()
                .setPipelineID(1001L)
                .setTriggerInput(json("{\"artifactName\": \"a-1.jar\", \"repositoryId\": \"r\"}"));

        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_SELECTION_INVALID",
            () -> triggerOrigin.prepareTrigger(pipelineBuildDto));

        assertNull(pipelineBuildDto.getTriggerContext());
        verifyNoInteractions(pipelineArtifactService, artifactServiceClient, triggerConfigDao);
    }

    @Test
    void prepareTriggerPassesTheErrorOfTheArtifactServiceOn() {
        when(pipelineArtifactService.select(1001L, "order-service-1.0.0.jar"))
            .thenThrow(
                new ArtifactException(
                    HttpStatus.BAD_REQUEST, "ARTIFACT_SELECTION_OUT_OF_RANGE", "out of range"));
        PipelineBuildDto pipelineBuildDto =
            new PipelineBuildDto()
                .setPipelineID(1001L)
                .setTriggerInput(json("{\"artifactName\": \"order-service-1.0.0.jar\"}"));

        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_SELECTION_OUT_OF_RANGE",
            () -> triggerOrigin.prepareTrigger(pipelineBuildDto));

        assertNull(pipelineBuildDto.getTriggerContext());
    }

    // ---- buildMessage：建单事务里 ----

    @Test
    void buildMessageCarriesTheSelectedArtifact() {
        PipelineBuildDto pipelineBuildDto =
            new PipelineBuildDto()
                .setPipelineID(1001L)
                .setExecutionAttempt(0)
                .setTriggerContext(selectedArtifact());

        BaseMessage message = triggerOrigin.buildMessage(pipelineBuildDto, 2002L);

        ArtifactMessageEntity artifact = assertInstanceOf(ArtifactMessageEntity.class, message);
        assertEquals(TriggerOrigin.ARTIFACT, artifact.getTriggerOrigin());
        assertEquals(1001L, artifact.getPipelineID());
        assertEquals(2002L, artifact.getPipelineBuildID());
        assertEquals(0, artifact.getExecutionAttempt());
        assertEquals(REPOSITORY_ID, artifact.getRepositoryId());
        assertEquals("demo", artifact.getRepositoryName());
        assertEquals("order-service-1.8.2.jar", artifact.getArtifactName());
        assertEquals("order-service", artifact.getUploadName());
        assertEquals("1.8.2", artifact.getVersion());
        assertEquals("jar", artifact.getExtension());
        assertEquals(Boolean.FALSE, artifact.getSnapshot());
        assertEquals(48_211_736L, artifact.getSizeBytes());
        assertEquals(SHA256, artifact.getSha256());
        assertEquals(Instant.parse("2026-12-08T07:30:00Z"), artifact.getUploadedAt());
        // 建单事务里不再访问制品库服务，也不重新读取触发源配置。
        verifyNoInteractions(artifactServiceClient, pipelineArtifactService, triggerConfigDao);
    }

    /** 没有经过 prepareTrigger() 就进了建单事务：让建单回滚，而不是建一个没有制品的构建。 */
    @Test
    void buildMessageFailsWhenNothingWasPrepared() {
        PipelineBuildDto pipelineBuildDto = new PipelineBuildDto().setPipelineID(1001L);

        IllegalStateException exception =
            assertThrows(
                IllegalStateException.class,
                () -> triggerOrigin.buildMessage(pipelineBuildDto, 2002L));

        assertEquals(
            "The selected artifact was not prepared before the build transaction:"
                + " pipelineID=1001",
            exception.getMessage());
        assertThrows(
            IllegalStateException.class,
            () ->
                triggerOrigin.buildMessage(
                    new PipelineBuildDto().setPipelineID(1001L).setTriggerContext("a-1.jar"),
                    2002L));
    }

    // ---- originInfo：创建流水线时选定的制品库 ----

    @Test
    void readsTheRepositoryAndTheUploadNameFromOriginInfo() {
        ArtifactTriggerOriginDto origin =
            assertInstanceOf(
                ArtifactTriggerOriginDto.class,
                triggerOrigin.parseTriggerOrigin(
                    json(
                        "{\"repositoryId\": \""
                            + REPOSITORY_ID
                            + "\", \"uploadName\": \"order-service\"}")));

        assertEquals(REPOSITORY_ID, origin.getRepositoryId());
        assertEquals("order-service", origin.getUploadName());
    }

    /** 不提供、null 和空字符串都表示不限定上传名。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "{\"repositoryId\": \"repo-1\"}",
            "{\"repositoryId\": \"repo-1\", \"uploadName\": null}",
            "{\"repositoryId\": \"repo-1\", \"uploadName\": \"\"}",
            "{\"repositoryId\": \"repo-1\", \"description\": \"fields we do not know\"}"
        })
    void theUploadNameIsOptional(String originInfo) {
        ArtifactTriggerOriginDto origin =
            (ArtifactTriggerOriginDto) triggerOrigin.parseTriggerOrigin(json(originInfo));

        assertEquals("repo-1", origin.getRepositoryId());
        assertEquals("", origin.getUploadName());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "null",
            "{}",
            "{\"repositoryId\": null}",
            "{\"repositoryId\": \"\"}",
            "{\"repositoryId\": \"  \"}",
            "{\"repositoryId\": 42}",
            "{\"repositoryId\": [\"repo-1\"]}",
            "{\"uploadName\": \"order-service\"}",
            "\"repo-1\"",
            "[]"
        })
    void requiresARepositoryInOriginInfo(String originInfo) {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_REPOSITORY_INVALID",
            () -> triggerOrigin.parseTriggerOrigin(json(originInfo)));
    }

    /** 这样的值不可能是某个制品库的标识，不必去问制品库服务，也不会被拼进请求路径。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "demo/../other", "a/b", "repo 1", "repo?x=1", "repo%2F1", "制品库", "repo.1"
        })
    void aRepositoryIdThatCannotExistIsNotFound(String repositoryId) {
        assertRejected(
            HttpStatus.NOT_FOUND,
            "ARTIFACT_REPOSITORY_NOT_FOUND",
            () ->
                triggerOrigin.parseTriggerOrigin(
                    JSON.createObjectNode().put("repositoryId", repositoryId)));
    }

    @Test
    void aRepositoryIdLongerThanTheColumnIsNotFound() {
        assertEquals(
            "a".repeat(64),
            ((ArtifactTriggerOriginDto)
                    triggerOrigin.parseTriggerOrigin(
                        JSON.createObjectNode().put("repositoryId", "a".repeat(64))))
                .getRepositoryId());
        assertRejected(
            HttpStatus.NOT_FOUND,
            "ARTIFACT_REPOSITORY_NOT_FOUND",
            () ->
                triggerOrigin.parseTriggerOrigin(
                    JSON.createObjectNode().put("repositoryId", "a".repeat(65))));
    }

    /** 上传名提供时必须符合长度和字符集的要求。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "\"order service\"",
            "\"order/service\"",
            "\"-order-service\"",
            "\".order-service\"",
            "\"order..service\"",
            "\"  \"",
            "\"订单服务\"",
            "42",
            "[\"order-service\"]"
        })
    void rejectsAnInvalidUploadName(String uploadName) {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_NAME_INVALID",
            () ->
                triggerOrigin.parseTriggerOrigin(
                    json("{\"repositoryId\": \"repo-1\", \"uploadName\": " + uploadName + "}")));
    }

    @Test
    void theUploadNameIsLimitedTo128Characters() {
        assertEquals(
            "a".repeat(128),
            ((ArtifactTriggerOriginDto)
                    triggerOrigin.parseTriggerOrigin(
                        JSON.createObjectNode()
                            .put("repositoryId", "repo-1")
                            .put("uploadName", "a".repeat(128))))
                .getUploadName());
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_NAME_INVALID",
            () ->
                triggerOrigin.parseTriggerOrigin(
                    JSON.createObjectNode()
                        .put("repositoryId", "repo-1")
                        .put("uploadName", "a".repeat(129))));
    }

    // ---- validateBeforeCreate：创建流水线的事务开始之前 ----

    @Test
    void validateBeforeCreateAsksTheArtifactServiceForTheRepository() {
        when(artifactServiceClient.getRepository(REPOSITORY_ID)).thenReturn(repository("ACTIVE"));

        triggerOrigin.validateBeforeCreate(createRequest(TriggerModel.MANUAL, originInfo()));

        verify(artifactServiceClient).getRepository(REPOSITORY_ID);
        // 这一步不写任何东西：触发源配置在创建流水线的事务里保存。
        verifyNoInteractions(triggerConfigDao);
    }

    /** branchPattern 对这个触发源不适用，带了也不看。 */
    @Test
    void validateBeforeCreateIgnoresTheBranchPattern() {
        when(artifactServiceClient.getRepository(REPOSITORY_ID)).thenReturn(repository("ACTIVE"));
        PipelineConfigRequest request = createRequest(TriggerModel.MANUAL, originInfo());
        request.setBranchPattern("release/");

        triggerOrigin.validateBeforeCreate(request);

        verify(artifactServiceClient).getRepository(REPOSITORY_ID);
    }

    @Test
    void validateBeforeCreateRejectsTheAutomaticTriggerModel() {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED",
            () ->
                triggerOrigin.validateBeforeCreate(
                    createRequest(TriggerModel.AUTOMATIC, originInfo())));

        verifyNoInteractions(artifactServiceClient);
    }

    @Test
    void validateBeforeCreateChecksTheFieldsBeforeCallingTheArtifactService() {
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_REPOSITORY_INVALID",
            () ->
                triggerOrigin.validateBeforeCreate(
                    createRequest(TriggerModel.MANUAL, json("{}"))));
        assertRejected(
            HttpStatus.BAD_REQUEST,
            "ARTIFACT_NAME_INVALID",
            () ->
                triggerOrigin.validateBeforeCreate(
                    createRequest(
                        TriggerModel.MANUAL,
                        json("{\"repositoryId\": \"repo-1\", \"uploadName\": \"a/b\"}"))));

        verifyNoInteractions(artifactServiceClient);
    }

    /** 制品库必须存在且为 ACTIVE。 */
    @ParameterizedTest
    @ValueSource(strings = {"DELETING", "DISABLED", "active"})
    void validateBeforeCreateRejectsARepositoryThatIsNotActive(String status) {
        when(artifactServiceClient.getRepository(REPOSITORY_ID)).thenReturn(repository(status));

        assertRejected(
            HttpStatus.NOT_FOUND,
            "ARTIFACT_REPOSITORY_NOT_FOUND",
            () ->
                triggerOrigin.validateBeforeCreate(
                    createRequest(TriggerModel.MANUAL, originInfo())));
    }

    @Test
    void validateBeforeCreatePassesTheErrorOfTheArtifactServiceOn() {
        when(artifactServiceClient.getRepository(REPOSITORY_ID))
            .thenThrow(
                new ArtifactException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ARTIFACT_SERVICE_UNAVAILABLE",
                    "Artifact service is unavailable"));

        assertRejected(
            HttpStatus.SERVICE_UNAVAILABLE,
            "ARTIFACT_SERVICE_UNAVAILABLE",
            () ->
                triggerOrigin.validateBeforeCreate(
                    createRequest(TriggerModel.MANUAL, originInfo())));
    }

    // ---- saveTriggerOrigin：创建流水线的事务里 ----

    @Test
    void saveTriggerOriginOnlyWritesTheRepositoryAndTheUploadName() {
        when(triggerConfigDao.save(any(ArtifactTriggerConfigEntity.class)))
            .thenAnswer(
                invocation ->
                    invocation.<ArtifactTriggerConfigEntity>getArgument(0).setId(55L));

        Long originID = triggerOrigin.saveTriggerOrigin(originInfo(), 1001L);

        assertEquals(55L, originID);
        ArgumentCaptor<ArtifactTriggerConfigEntity> captor =
            ArgumentCaptor.forClass(ArtifactTriggerConfigEntity.class);
        verify(triggerConfigDao).save(captor.capture());
        ArtifactTriggerConfigEntity config = captor.getValue();
        assertEquals(1001L, config.getPipelineId());
        assertEquals(REPOSITORY_ID, config.getRepositoryId());
        assertEquals("order-service", config.getUploadName());
        // UTC，截到微秒。
        LocalDateTime expected = LocalDateTime.of(2026, 12, 8, 8, 0, 0, 123_456_000);
        assertEquals(expected, config.getCreatedAt());
        assertEquals(expected, config.getUpdatedAt());
        // 这一步在创建流水线的事务里，不再访问制品库服务。
        verifyNoInteractions(artifactServiceClient, pipelineArtifactService);
    }

    @Test
    void saveTriggerOriginStoresAnEmptyUploadNameWhenThePipelineIsNotRestricted() {
        when(triggerConfigDao.save(any(ArtifactTriggerConfigEntity.class)))
            .thenAnswer(
                invocation ->
                    invocation.<ArtifactTriggerConfigEntity>getArgument(0).setId(56L));

        triggerOrigin.saveTriggerOrigin(json("{\"repositoryId\": \"repo-1\"}"), 1002L);

        ArgumentCaptor<ArtifactTriggerConfigEntity> captor =
            ArgumentCaptor.forClass(ArtifactTriggerConfigEntity.class);
        verify(triggerConfigDao).save(captor.capture());
        assertEquals("", captor.getValue().getUploadName());
    }

    private static JsonNode originInfo() {
        return json(
            "{\"repositoryId\": \"" + REPOSITORY_ID + "\", \"uploadName\": \"order-service\"}");
    }

    private static PipelineConfigRequest createRequest(
        TriggerModel triggerModel, JsonNode originInfo) {
        PipelineConfigRequest request = new PipelineConfigRequest();
        request.setTriggerOrigin(TriggerOrigin.ARTIFACT);
        request.setTriggerModel(triggerModel);
        request.setOriginInfo(originInfo);
        return request;
    }

    private static ArtifactRepositoryInfo repository(String status) {
        return new ArtifactRepositoryInfo(REPOSITORY_ID, "demo", "JAVA", status);
    }

    private static SelectedArtifactInfo selectedArtifact() {
        return new SelectedArtifactInfo(
            new ArtifactRepositoryRef(REPOSITORY_ID, "demo", "JAVA"),
            "order-service-1.8.2.jar",
            "order-service",
            "1.8.2",
            "jar",
            false,
            48_211_736L,
            SHA256,
            Instant.parse("2026-12-08T07:30:00Z"));
    }

    private static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException(text, exception);
        }
    }

    private static void assertRejected(HttpStatus status, String code, Executable call) {
        ArtifactException exception = assertThrows(ArtifactException.class, call);
        assertEquals(code, exception.getCode());
        assertEquals(status.value(), exception.getStatus().value());
    }
}
