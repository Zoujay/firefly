package firefly.artifact.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;

import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.model.ArtifactRepositoryType;
import firefly.artifact.support.ArtifactIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

class ArtifactRepositoryIntegrationTests extends ArtifactIntegrationTestSupport {

    private static final String REPOSITORIES = "/api/artifacts/repositories";

    @ParameterizedTest
    @EnumSource(ArtifactRepositoryType.class)
    void createsARepositoryOfEachType(ArtifactRepositoryType type) throws Exception {
        String name = "repo-" + type.name().toLowerCase(Locale.ROOT);

        MvcResult result =
            create(name, type.name(), "订单服务的发布包", BUCKET)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.type").value(type.name()))
                .andExpect(jsonPath("$.description").value("订单服务的发布包"))
                .andExpect(jsonPath("$.storageType").value("TOS"))
                .andExpect(jsonPath("$.bucket").value(BUCKET))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.createdAt").value("2026-12-08T08:00:00Z"))
                .andReturn();

        String id = json(result).get("id").asText();
        ArtifactRepositoryEntity saved = repositoryDao.findByPublicId(id).orElseThrow();
        assertEquals(name, saved.getRepositoryName());
        assertEquals(type, saved.getRepositoryType());
        assertEquals("订单服务的发布包", saved.getDescription());
        assertEquals("TOS", saved.getStorageType());
        assertEquals(BUCKET, saved.getBucketName());
        assertEquals("ACTIVE", saved.getStatus());
        assertEquals("", saved.getCreatedBy());
        assertEquals(LocalDateTime.of(2026, 12, 8, 8, 0), saved.getCreatedAt());
        assertEquals(1, repositoryDao.count());

        // 查询返回同样的结构。
        mockMvc
            .perform(get(REPOSITORIES + "/" + id))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(id))
            .andExpect(jsonPath("$.name").value(name))
            .andExpect(jsonPath("$.type").value(type.name()))
            .andExpect(jsonPath("$.bucket").value(BUCKET))
            .andExpect(jsonPath("$.createdAt").value("2026-12-08T08:00:00Z"));

        // 新建只核对 Bucket，不向它写入任何对象。
        assertEquals(1, storage().checkBucketCalls());
        assertEquals(0, storage().putCalls());
        assertEquals(0, storage().objectCount());
    }

    @Test
    void descriptionDefaultsToEmpty() throws Exception {
        create("order-artifacts", "JAVA", null, BUCKET)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.description").value(""));
    }

    @Test
    void newRepositoryCanReceiveUploadsImmediately() throws Exception {
        MvcResult created =
            create("order-artifacts", "JAVA", null, BUCKET)
                .andExpect(status().isCreated())
                .andReturn();
        ArtifactRepositoryEntity repository =
            repositoryDao.findByPublicId(json(created).get("id").asText()).orElseThrow();

        upload(repository, "1.8.2", "order-service.jar", bytes("jar"))
            .andExpect(status().isCreated());
    }

    @Test
    void missingOrUnknownTypeIsRejected() throws Exception {
        create("order-artifacts", null, null, BUCKET)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"))
            .andExpect(jsonPath("$.message").isNotEmpty())
            .andExpect(jsonPath("$.timestamp").isNotEmpty());
        create("order-artifacts", "NODE", null, BUCKET)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));
        create("order-artifacts", "java", null, BUCKET)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));

        assertNothingCreated();
    }

    /** 字段不合法时在核对 Bucket 之前就拒绝。 */
    @Test
    void invalidFieldsAreRejectedBeforeTheBucketIsChecked() throws Exception {
        create("Order_Artifacts", "JAVA", null, BUCKET)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));
        create("order-artifacts", "JAVA", "d".repeat(513), BUCKET)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));
        create("order-artifacts", "JAVA", null, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));
        create("order-artifacts", "JAVA", null, "Not_A_Bucket")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));

        assertNothingCreated();
    }

    @Test
    void unreadableRequestBodyIsRejected() throws Exception {
        mockMvc
            .perform(post(REPOSITORIES).contentType(MediaType.APPLICATION_JSON).content("{not"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));
        mockMvc
            .perform(post(REPOSITORIES).contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_INVALID"));

        assertNothingCreated();
    }

    @Test
    void duplicateNameIsAConflict() throws Exception {
        create("order-artifacts", "JAVA", null, BUCKET).andExpect(status().isCreated());

        // 接口不是幂等的：同名的第二次请求返回 409，类型不同也一样。
        create("order-artifacts", "JAVA", null, BUCKET)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NAME_EXISTS"));
        create("order-artifacts", "PYTHON", null, BUCKET)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NAME_EXISTS"));

        assertEquals(1, repositoryDao.count());
        assertEquals(
            ArtifactRepositoryType.JAVA,
            repositoryDao.findAll().get(0).getRepositoryType());
    }

    @Test
    void missingBucketIsRejectedAndNothingIsSaved() throws Exception {
        create("order-artifacts", "JAVA", null, "no-such-bucket")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_BUCKET_NOT_FOUND"));

        assertEquals(1, storage().checkBucketCalls());
        assertEquals(0, repositoryDao.count());
    }

    @Test
    void bucketInAnotherRegionIsRejectedAndNothingIsSaved() throws Exception {
        storage().addBucketInOtherRegion("shanghai-artifacts");

        create("order-artifacts", "JAVA", null, "shanghai-artifacts")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_BUCKET_REGION_MISMATCH"));

        assertEquals(0, repositoryDao.count());
    }

    /** 凭据无效、没有权限、网络错误：消息里带脱敏后的 Provider 错误码和 RequestId。 */
    @Test
    void failedBucketCheckIsABadGatewayAndNothingIsSaved() throws Exception {
        storage().failBucketCheck();

        create("order-artifacts", "JAVA", null, BUCKET)
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.code").value("ARTIFACT_BUCKET_CHECK_FAILED"))
            .andExpect(
                jsonPath("$.message")
                    .value(
                        "Failed to check the bucket: TOS HeadBucket failed: status=403,"
                            + " code=AccessDenied, requestId=fake-request"));

        assertEquals(0, repositoryDao.count());
    }

    @Test
    void bucketIsCheckedOutsideAnyTransaction() throws Exception {
        create("order-artifacts", "JAVA", null, BUCKET).andExpect(status().isCreated());
        create("other-artifacts", "GOLANG", null, "no-such-bucket")
            .andExpect(status().isBadRequest());

        assertEquals(2, storage().checkBucketCalls());
        assertEquals(List.of(), storage().callsInsideTransaction());
    }

    @Test
    void listsRepositoriesNewestFirstInPages() throws Exception {
        create("repo-one", "JAVA", null, BUCKET).andExpect(status().isCreated());
        create("repo-two", "GOLANG", null, BUCKET).andExpect(status().isCreated());
        create("repo-three", "PYTHON", null, BUCKET).andExpect(status().isCreated());

        mockMvc
            .perform(get(REPOSITORIES).param("page", "1").param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(3))
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.size").value(2))
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].name").value("repo-three"))
            .andExpect(jsonPath("$.items[1].name").value("repo-two"));
        mockMvc
            .perform(get(REPOSITORIES).param("page", "2").param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(3))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].name").value("repo-one"));
        mockMvc
            .perform(get(REPOSITORIES))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.size").value(20))
            .andExpect(jsonPath("$.items.length()").value(3));
    }

    @Test
    void invalidPageParametersAreRejected() throws Exception {
        mockMvc.perform(get(REPOSITORIES).param("page", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(get(REPOSITORIES).param("size", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(get(REPOSITORIES).param("size", "101")).andExpect(status().isBadRequest());
        mockMvc.perform(get(REPOSITORIES).param("size", "100")).andExpect(status().isOk());
    }

    @Test
    void unknownRepositoryIsNotFound() throws Exception {
        mockMvc
            .perform(get(REPOSITORIES + "/no-such-repository"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));
        mockMvc
            .perform(delete(REPOSITORIES + "/no-such-repository"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));
    }

    /** 删除只移除索引里的记录，不触碰 Bucket。 */
    @Test
    void emptyRepositoryCanBeDeleted() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        mockMvc
            .perform(delete(REPOSITORIES + "/" + repository.getPublicId()))
            .andExpect(status().isNoContent());

        assertFalse(repositoryDao.findByPublicId(repository.getPublicId()).isPresent());
        mockMvc
            .perform(get(REPOSITORIES + "/" + repository.getPublicId()))
            .andExpect(status().isNotFound());
        assertEquals(List.of(), storage().callsInsideTransaction());
        assertEquals(0, storage().putCalls() + storage().headObjectCalls());

        // 名称随之空出来，可以再建一个同名的制品库。
        create("order-artifacts", "PYTHON", null, BUCKET).andExpect(status().isCreated());
    }

    @Test
    void repositoryWithArtifactsCannotBeDeleted() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        upload(repository, "1.8.2", "order-service.jar", bytes("jar"))
            .andExpect(status().isCreated());

        mockMvc
            .perform(delete(REPOSITORIES + "/" + repository.getPublicId()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_EMPTY"));

        assertTrue(repositoryDao.findByPublicId(repository.getPublicId()).isPresent());
        assertEquals(1, artifactDao.countByRepositoryId(repository.getId()));
        assertEquals(1, storage().objectCount());
    }

    private ResultActions create(String name, String type, String description, String bucket)
        throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", type);
        body.put("description", description);
        body.put("bucket", bucket);
        JsonNode json = objectMapper.valueToTree(body);
        return mockMvc.perform(
            post(REPOSITORIES)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(json)));
    }

    private void assertNothingCreated() {
        assertEquals(0, repositoryDao.count());
        assertEquals(0, storage().checkBucketCalls());
    }
}
