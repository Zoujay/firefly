package firefly.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.exception.ArtifactException;
import firefly.artifact.service.ArtifactDeliveryService;
import firefly.artifact.service.ArtifactDownload;
import firefly.artifact.service.SelectedArtifact;
import firefly.artifact.support.ArtifactPipelineIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;

/**
 * ArtifactDeliveryService，部署插件取得制品的入口：真实的 Service 和 MySQL，加一个模拟的制品库
 * 服务。构建是通过手动执行接口建出来的，所以这里读到的快照就是执行时写下的那一份。
 */
@ExtendWith(OutputCaptureExtension.class)
class ArtifactDeliveryIntegrationTests extends ArtifactPipelineIntegrationTestSupport {

    private static final String ARTIFACT_NAME = "order-service-1.8.2.jar";
    private static final String SNAPSHOT_NAME = "order-service-1.9.0-SNAPSHOT.jar";
    private static final String SNAPSHOT_SHA256 =
        "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae";

    /** 预签名地址：签名在查询串里，拿到它就能下载，所以不能出现在日志和异常里。 */
    private static final String SIGNATURE = "X-Tos-Signature=4f0c1d7e9a2b";
    private static final String DOWNLOAD_HOST = "firefly-artifacts.tos.example.test";
    private static final String DOWNLOAD_URL =
        "https://" + DOWNLOAD_HOST + "/demo/" + ARTIFACT_NAME + "?X-Tos-Expires=600&" + SIGNATURE;

    @Autowired
    private ArtifactDeliveryService artifactDeliveryService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void findsTheSelectedArtifactOfABuild() throws Exception {
        Long buildId = buildWithTheSelectedArtifact();

        SelectedArtifact selected =
            artifactDeliveryService.findSelectedArtifact(buildId).orElseThrow();

        assertEquals("demo", selected.repositoryName());
        assertEquals(ARTIFACT_NAME, selected.artifactName());
        assertEquals("order-service", selected.uploadName());
        assertEquals("1.8.2", selected.version());
        assertEquals("jar", selected.extension());
        assertFalse(selected.snapshot());
        assertEquals(SIZE, selected.sizeBytes());
        assertEquals(SHA256, selected.sha256());
        assertEquals(
            artifactTriggerDao.findByPipelineBuildId(buildId).orElseThrow().getId(),
            selected.triggerId());
        // 快照在流水线服务自己的数据库里，读它不需要制品库服务。
        assertArtifactServiceNotCalled();
    }

    /** 构建不是由制品库触发的：没有快照，也取不了下载地址。 */
    @Test
    void aBuildOfAnotherTriggerOriginHasNoSelectedArtifact() throws Exception {
        Long pipelineId = createVolcanoPipeline();
        MvcResult result =
            trigger(pipelineId, "VOLCANO", null).andExpect(status().isOk()).andReturn();
        Long buildId = Long.valueOf(result.getResponse().getContentAsString());

        assertTrue(artifactDeliveryService.findSelectedArtifact(buildId).isEmpty());
        assertTrue(artifactDeliveryService.findSelectedArtifact(Long.MAX_VALUE).isEmpty());
        IllegalStateException exception =
            assertThrows(
                IllegalStateException.class,
                () -> artifactDeliveryService.prepareDownload(buildId));
        assertEquals(
            "Pipeline build " + buildId + " was not triggered by an artifact repository",
            exception.getMessage());
        assertArtifactServiceNotCalled();
    }

    @Test
    void prepareDownloadSendsTheChecksumAndSizeOfTheSnapshot(CapturedOutput output)
        throws Exception {
        Long buildId = buildWithTheSelectedArtifact();
        Map<String, Long> before = artifactService.rowCounts();
        // 请求体恰好是快照里的 SHA-256 和大小，没有别的字段。
        artifactService.expect(
            HttpMethod.POST,
            downloadUrlPath(ARTIFACT_NAME),
            json(downloadJson()),
            checksumAndSize(SHA256, SIZE));

        ArtifactDownload download = artifactDeliveryService.prepareDownload(buildId);

        // 地址、过期时间和请求头来自制品库服务。
        assertEquals(DOWNLOAD_URL, download.url());
        assertEquals(Instant.parse("2026-12-08T08:10:00Z"), download.expiresAt());
        assertEquals(Map.of("If-Match", "\"etag-1\""), download.headers());
        // 制品名、大小和 SHA-256 来自快照。
        assertEquals(ARTIFACT_NAME, download.artifactName());
        assertEquals(SIZE, download.sizeBytes());
        assertEquals(SHA256, download.sha256());
        // 调用制品库服务时没有事务；取下载地址什么都不写。
        assertCalledOnceBeforeAnyWrite(before);
        assertNothingWritten(before);
        // 地址只在返回值里：不进日志，toString() 里也没有。
        assertNoDownloadUrl(output.getAll());
        assertNoDownloadUrl(download.toString());
    }

    /**
     * 制品库服务的响应不完整（这里少了过期时间）：这次失败会写一条日志，但日志和异常里都不带
     * 响应体，也就不带地址。
     */
    @Test
    void anUnusableDownloadResponseDoesNotLeakTheUrl(CapturedOutput output) throws Exception {
        Long buildId = buildWithTheSelectedArtifact();
        artifactService.expect(
            HttpMethod.POST,
            downloadUrlPath(ARTIFACT_NAME),
            json("{\"url\": \"" + DOWNLOAD_URL + "\", \"headers\": {}}"));

        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> artifactDeliveryService.prepareDownload(buildId));

        assertEquals(503, exception.getStatus().value());
        assertEquals("ARTIFACT_SERVICE_UNAVAILABLE", exception.getCode());
        // 这条日志确实写出来了，所以下面"日志里没有地址"不是因为什么都没有记。
        assertTrue(
            output.getAll().contains("Artifact service returned an incomplete response"),
            "the failure was not logged");
        assertNoDownloadUrl(output.getAll());
        assertNoDownloadUrl(String.valueOf(exception.getMessage()));
        assertNoDownloadUrl(String.valueOf(exception.getCause()));
    }

    /** 制品库服务返回的错误码原样成为失败原因，部署 Job 据此失败。 */
    @ParameterizedTest
    @CsvSource({
        "409, ARTIFACT_OVERWRITTEN, Artifact was uploaded again after it was selected",
        "409, ARTIFACT_OBJECT_MISSING, Artifact object is missing",
        "409, ARTIFACT_OBJECT_CHANGED, Artifact object does not match the index",
        "502, ARTIFACT_STORAGE_FAILED, Storage request failed",
        "404, ARTIFACT_NOT_FOUND, Artifact was not found",
        "404, ARTIFACT_REPOSITORY_NOT_FOUND, Artifact repository was not found"
    })
    void theErrorOfTheArtifactServiceBecomesTheFailureReason(
        int status, String code, String message) throws Exception {
        Long buildId = buildWithTheSelectedArtifact();
        artifactService.expect(
            HttpMethod.POST, downloadUrlPath(ARTIFACT_NAME), error(status, code, message));

        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> artifactDeliveryService.prepareDownload(buildId));

        assertEquals(status, exception.getStatus().value());
        assertEquals(code, exception.getCode());
        assertEquals(message, exception.getMessage());
        artifactService.verify();
    }

    /**
     * 选中的 SNAPSHOT 在触发之后被覆盖：带去的仍然是触发时的 SHA-256 和大小，制品库服务据此
     * 拒绝，这次构建不会部署成新上传的内容。
     */
    @Test
    void aSnapshotOverwrittenAfterTheTriggerFailsTheDownload() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        Long buildId =
            triggerBuild(
                pipelineId,
                "order-service",
                selectedJson(
                    SNAPSHOT_NAME,
                    "order-service",
                    "1.9.0-SNAPSHOT",
                    "jar",
                    true,
                    1_024L,
                    SNAPSHOT_SHA256));
        artifactService.expect(
            HttpMethod.POST,
            downloadUrlPath(SNAPSHOT_NAME),
            error(409, "ARTIFACT_OVERWRITTEN", "Artifact was uploaded again"),
            checksumAndSize(SNAPSHOT_SHA256, 1_024L));

        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> artifactDeliveryService.prepareDownload(buildId));

        assertEquals(409, exception.getStatus().value());
        assertEquals("ARTIFACT_OVERWRITTEN", exception.getCode());
        artifactService.verify();
    }

    @ParameterizedTest
    @MethodSource("unavailable")
    void prepareDownloadFailsWithServiceUnavailableWhenTheArtifactServiceIsDown(
        ResponseCreator failure) throws Exception {
        Long buildId = buildWithTheSelectedArtifact();
        artifactService.expect(HttpMethod.POST, downloadUrlPath(ARTIFACT_NAME), failure);

        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> artifactDeliveryService.prepareDownload(buildId));

        assertEquals(503, exception.getStatus().value());
        assertEquals("ARTIFACT_SERVICE_UNAVAILABLE", exception.getCode());
        // 恰好一次请求：不重试。
        artifactService.verify();
        assertEquals(1, artifactService.calls().size());
    }

    /** 取下载地址是一次远程调用：在事务里调用会被拒绝，请求不会发出去。 */
    @Test
    void prepareDownloadIsRejectedInsideATransaction() throws Exception {
        Long buildId = buildWithTheSelectedArtifact();

        IllegalStateException exception =
            assertThrows(
                IllegalStateException.class,
                () ->
                    transactionTemplate.execute(
                        status -> artifactDeliveryService.prepareDownload(buildId)));

        assertEquals(
            "Preparing the artifact download must run with no transaction or connection bound"
                + " to the thread",
            exception.getMessage());
        assertArtifactServiceNotCalled();
    }

    /** 创建一条流水线，选中 order-service-1.8.2.jar 触发一次，返回构建 ID。 */
    private Long buildWithTheSelectedArtifact() throws Exception {
        Long pipelineId = createArtifactPipeline("order-service");
        return triggerBuild(pipelineId, "order-service", selectedJson());
    }

    /** 下载地址接口的请求体：只有 SHA-256 和大小两个字段，值与给定的相同。 */
    private static RequestMatcher checksumAndSize(String sha256, long sizeBytes) {
        return content()
            .json(
                "{\"sha256\": \"" + sha256 + "\", \"sizeBytes\": " + sizeBytes + "}",
                JsonCompareMode.STRICT);
    }

    private static String downloadJson() {
        return """
            {
              "url": "%s",
              "expiresAt": "2026-12-08T08:10:00Z",
              "headers": {"If-Match": "\\"etag-1\\""}
            }
            """
            .formatted(DOWNLOAD_URL);
    }

    private static void assertNoDownloadUrl(String text) {
        assertFalse(text.contains(SIGNATURE), "the download URL leaked");
        assertFalse(text.contains(DOWNLOAD_HOST), "the download URL leaked");
    }
}
