package firefly.artifact.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.model.ArtifactRepositoryType;
import firefly.artifact.support.ArtifactIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只给流水线服务用的"下载地址"接口。 */
@ExtendWith(OutputCaptureExtension.class)
class ArtifactDownloadUrlIntegrationTests extends ArtifactIntegrationTestSupport {

    private static final String RELEASE = "order-service-1.8.2.jar";
    private static final String SNAPSHOT = "order-service-1.9.0-SNAPSHOT.jar";

    /** Bucket 没有开启版本控制：地址不绑定版本，响应里带着下载时必须带上的 If-Match。 */
    @Test
    void urlForAnUnversionedObjectRequiresIfMatch(CapturedOutput output) throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());
        String etag = storage().object(BUCKET, objectKey(repository, RELEASE)).etag();
        tick();

        MvcResult result =
            downloadUrl(repository, RELEASE, sha256Hex(content), content.length)
                .andExpect(status().isOk())
                .andExpect(
                    jsonPath("$.url")
                        .value(
                            startsWith(
                                "https://firefly-artifacts.fake-tos.test/order-artifacts/"
                                    + "order-service-1.8.2.jar?X-Tos-Expires=600")))
                .andExpect(jsonPath("$.url").value(not(containsString("versionId"))))
                // 配置的有效期是 10 分钟，从生成地址的时刻算起。
                .andExpect(jsonPath("$.expiresAt").value("2026-12-08T08:10:01Z"))
                .andExpect(jsonPath("$.headers.length()").value(1))
                .andExpect(jsonPath("$.headers['If-Match']").value(etag))
                .andExpect(jsonPath("$.length()").value(3))
                .andReturn();

        assertTrue(etag.startsWith("\"") && etag.endsWith("\""));
        assertEquals(1, storage().headObjectCalls());
        assertEquals(1, storage().presignCalls());
        assertEquals(List.of(), storage().callsInsideTransaction());
        // 预签名地址只出现在这一次响应里，不写进日志。
        String url = json(result).get("url").asText();
        assertTrue(url.contains("X-Tos-Signature=fake-signature"));
        assertFalse(output.getAll().contains("fake-signature"));
        assertFalse(output.getAll().contains(url));
    }

    /** Bucket 开启了版本控制：地址绑定这个制品的 VersionId，不需要额外的请求头。 */
    @Test
    void urlForAVersionedObjectIsBoundToItsVersion() throws Exception {
        storage().enableVersioning(BUCKET);
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());

        downloadUrl(repository, RELEASE, sha256Hex(content), content.length)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.url").value(containsString("&versionId=v1&")))
            .andExpect(jsonPath("$.expiresAt").value("2026-12-08T08:10:00Z"))
            .andExpect(jsonPath("$.headers.length()").value(0));
    }

    /** 触发之后 SNAPSHOT 被重新上传：已经选中旧内容的构建失败，不会改为交出新内容。 */
    @Test
    void artifactOverwrittenAfterSelectionIsRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] selected = bytes("snapshot build 1");
        byte[] rebuilt = bytes("snapshot build 2, a little longer");
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", selected)
            .andExpect(status().isCreated());
        tick();
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", rebuilt)
            .andExpect(status().isOk());

        downloadUrl(repository, SNAPSHOT, sha256Hex(selected), selected.length)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OVERWRITTEN"))
            .andExpect(jsonPath("$.url").doesNotExist());
        // 只有大小对不上，或者只有 SHA-256 对不上，也一样。
        downloadUrl(repository, SNAPSHOT, sha256Hex(rebuilt), rebuilt.length + 1)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OVERWRITTEN"));
        downloadUrl(repository, SNAPSHOT, sha256Hex(selected), rebuilt.length)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OVERWRITTEN"));
        // 这一层核对只看索引，不访问存储。
        assertEquals(0, storage().headObjectCalls());
        assertEquals(0, storage().presignCalls());

        // 重新执行流水线、选中新内容之后可以取到地址。
        downloadUrl(repository, SNAPSHOT, sha256Hex(rebuilt), rebuilt.length)
            .andExpect(status().isOk());
    }

    /** Bucket 开着版本控制时旧内容其实还在，但制品库服务不使用历史版本。 */
    @Test
    void overwrittenSnapshotIsRejectedEvenWhenTheBucketKeepsOldVersions() throws Exception {
        storage().enableVersioning(BUCKET);
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] selected = bytes("snapshot build 1");
        byte[] rebuilt = bytes("snapshot build 2");
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", selected)
            .andExpect(status().isCreated());
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", rebuilt)
            .andExpect(status().isOk());

        downloadUrl(repository, SNAPSHOT, sha256Hex(selected), selected.length)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OVERWRITTEN"));
        downloadUrl(repository, SNAPSHOT, sha256Hex(rebuilt), rebuilt.length)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.url").value(containsString("&versionId=v2&")));
    }

    /** 重新上传的内容和原来完全相同时不算被覆盖。 */
    @Test
    void artifactOverwrittenWithIdenticalContentIsStillDeliverable() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the same snapshot build");
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", content)
            .andExpect(status().isCreated());
        tick();
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", content)
            .andExpect(status().isOk());

        downloadUrl(repository, SNAPSHOT, sha256Hex(content), content.length)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.url").isNotEmpty());
    }

    @Test
    void missingObjectIsRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());
        storage().removeObject(BUCKET, objectKey(repository, RELEASE));

        downloadUrl(repository, RELEASE, sha256Hex(content), content.length)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OBJECT_MISSING"))
            .andExpect(jsonPath("$.url").doesNotExist());

        assertEquals(0, storage().presignCalls());
    }

    /** 对象被制品库服务之外的途径改过：大小变了，或者大小没变而 ETag 变了。 */
    @Test
    void objectChangedOutsideTheServiceIsRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());

        storage().replaceObject(BUCKET, objectKey(repository, RELEASE), bytes("another size"));
        downloadUrl(repository, RELEASE, sha256Hex(content), content.length)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OBJECT_CHANGED"));

        byte[] sameSize = bytes("THE BYTES OF ORDER-SERVICE 1.8.2");
        assertEquals(content.length, sameSize.length);
        storage().replaceObject(BUCKET, objectKey(repository, RELEASE), sameSize);
        downloadUrl(repository, RELEASE, sha256Hex(content), content.length)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OBJECT_CHANGED"))
            .andExpect(jsonPath("$.url").doesNotExist());

        assertEquals(0, storage().presignCalls());
    }

    /**
     * 设计文档 7.7 的已知限制：覆盖 SNAPSHOT 时对象已经被改写，登记之前失败了，索引里还是旧的
     * 大小和校验值。这样的制品在取下载地址时被发现，重新上传成功之后恢复。
     */
    @Test
    void failedOverwriteIsDetectedWhenTheUrlIsRequested() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] indexed = bytes("snapshot build 1");
        byte[] halfUploaded = bytes("snapshot build 2 that never got registered");
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", indexed)
            .andExpect(status().isCreated());
        tick();
        mockMvc
            .perform(
                put(uploadUrl(repository, "1.9.0-SNAPSHOT", "order-service.jar"))
                    .header("X-Firefly-Sha256", sha256Hex(bytes("what the uploader meant")))
                    .content(halfUploaded))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_CHECKSUM_MISMATCH"));
        ArtifactEntity artifact = artifact(repository, SNAPSHOT);
        assertEquals(sha256Hex(indexed), artifact.getSha256());

        downloadUrl(repository, SNAPSHOT, artifact.getSha256(), artifact.getSizeBytes())
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_OBJECT_CHANGED"));

        tick();
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", halfUploaded)
            .andExpect(status().isOk());
        downloadUrl(repository, SNAPSHOT, sha256Hex(halfUploaded), halfUploaded.length)
            .andExpect(status().isOk());
    }

    @Test
    void storageFailureIsABadGateway() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());
        storage().failHeadObject();

        downloadUrl(repository, RELEASE, sha256Hex(content), content.length)
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.code").value("ARTIFACT_STORAGE_FAILED"))
            .andExpect(
                jsonPath("$.message")
                    .value(
                        "Failed to prepare the download: TOS HeadObject failed: status=503,"
                            + " code=ServiceUnavailable, requestId=fake-request"))
            .andExpect(jsonPath("$.url").doesNotExist());
    }

    @Test
    void unknownArtifactOrRepositoryIsNotFound() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        ArtifactRepositoryEntity other = givenRepository("other", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());

        downloadUrl(repository, "order-service-9.9.9.jar", sha256Hex(content), content.length)
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        // 别的制品库里的同名制品不算。
        downloadUrl(other, RELEASE, sha256Hex(content), content.length)
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        mockMvc
            .perform(
                post("/internal/artifacts/repositories/no-such-repository/artifacts/"
                        + RELEASE
                        + "/download-url")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(sha256Hex(content), (long) content.length)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));

        assertEquals(0, storage().headObjectCalls());
    }

    @Test
    void requestMustCarryTheSnapshotChecksumAndSize() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");
        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated());
        String url = internalUrl(repository) + "/artifacts/" + RELEASE + "/download-url";

        for (String body :
            new String[] {
                "{}",
                "{\"sha256\": \"" + sha256Hex(content) + "\"}",
                "{\"sizeBytes\": " + content.length + "}",
                "{\"sha256\": \"\", \"sizeBytes\": " + content.length + "}"
            }) {
            mockMvc
                .perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
        mockMvc
            .perform(post(url).contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest());

        assertEquals(0, storage().headObjectCalls());
        assertEquals(0, storage().presignCalls());
    }

    private ResultActions downloadUrl(
        ArtifactRepositoryEntity repository, String artifactName, String sha256, long sizeBytes)
        throws Exception {
        return mockMvc.perform(
            post(internalUrl(repository) + "/artifacts/" + artifactName + "/download-url")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(sha256, sizeBytes)));
    }

    private String body(String sha256, Long sizeBytes) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sha256", sha256);
        body.put("sizeBytes", sizeBytes);
        return objectMapper.writeValueAsString(body);
    }
}
