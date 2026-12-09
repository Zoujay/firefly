package firefly.artifact.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.model.ArtifactRepositoryType;
import firefly.artifact.support.ArtifactIntegrationTestSupport;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

/** 制品列表和制品详情。它们只读索引，所以这里的制品大多直接写进索引，不经过上传。 */
class ArtifactQueryIntegrationTests extends ArtifactIntegrationTestSupport {

    @Test
    void listsArtifactsNewestFirst() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "alpha", "1.0", at(10));
        givenArtifact(repository, "beta", "1.0", at(30));
        givenArtifact(repository, "gamma", "1.0", at(20));
        // 上传时间相同的两个制品，后写入的（id 更大）排在前面。
        givenArtifact(repository, "delta", "1.0", at(40));
        givenArtifact(repository, "delta", "2.0", at(40));

        MvcResult result =
            mockMvc
                .perform(get(artifactsUrl(repository)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.items[2].uploadName").value("beta"))
                .andExpect(jsonPath("$.items[2].version").value("1.0"))
                .andExpect(jsonPath("$.items[2].snapshot").value(false))
                .andExpect(jsonPath("$.items[2].sizeBytes").value("beta-1.0.jar".length()))
                .andExpect(
                    jsonPath("$.items[2].sha256").value(sha256Hex(bytes("beta-1.0.jar"))))
                .andExpect(jsonPath("$.items[2].uploadedAt").value("2026-12-01T00:00:30Z"))
                .andExpect(jsonPath("$.items[2].uploadedBy").value(""))
                .andReturn();

        assertEquals(
            List.of(
                "delta-2.0.jar",
                "delta-1.0.jar",
                "beta-1.0.jar",
                "gamma-1.0.jar",
                "alpha-1.0.jar"),
            artifactNames(result));
    }

    @Test
    void pagesThroughTheList() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        for (int index = 1; index <= 5; index++) {
            givenArtifact(repository, "app", index + ".0", at(index));
        }

        assertEquals(List.of("app-5.0.jar", "app-4.0.jar"), page(repository, 1, 2, 5));
        assertEquals(List.of("app-3.0.jar", "app-2.0.jar"), page(repository, 2, 2, 5));
        assertEquals(List.of("app-1.0.jar"), page(repository, 3, 2, 5));
        assertEquals(List.of(), page(repository, 4, 2, 5));
        assertEquals(List.of(), page(repository, 1000, 100, 5));
    }

    @Test
    void filtersByUploadName() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "alpha", "1.0", at(1));
        givenArtifact(repository, "beta", "1.0", at(2));
        givenArtifact(repository, "alpha", "2.0", at(3));
        givenArtifact(repository, "beta", "2.0", at(4));
        givenArtifact(repository, "alpha", "3.0-SNAPSHOT", at(5));

        MvcResult alpha =
            mockMvc
                .perform(get(artifactsUrl(repository)).param("uploadName", "alpha"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].snapshot").value(true))
                .andReturn();
        assertEquals(
            List.of("alpha-3.0-SNAPSHOT.jar", "alpha-2.0.jar", "alpha-1.0.jar"),
            artifactNames(alpha));

        MvcResult secondPage =
            mockMvc
                .perform(
                    get(artifactsUrl(repository))
                        .param("uploadName", "alpha")
                        .param("page", "2")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andReturn();
        assertEquals(List.of("alpha-1.0.jar"), artifactNames(secondPage));

        // 上传名区分大小写；不存在的上传名、不可能是上传名的值，都只是没有结果。
        for (String uploadName : new String[] {"ALPHA", "alph", "no-such-name", "订单服务", "a b"}) {
            mockMvc
                .perform(get(artifactsUrl(repository)).param("uploadName", uploadName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items.length()").value(0));
        }
        // 空的 uploadName 等于没有过滤。
        mockMvc
            .perform(get(artifactsUrl(repository)).param("uploadName", ""))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(5));
    }

    /** 制品名里有点：路径里的制品名要整个拿来匹配，不能被当成"文件名.扩展名"截掉一段。 */
    @Test
    void artifactNameWithDotsIsMatchedInFull() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "order-service", "1.8.2", at(1));

        mockMvc
            .perform(get(artifactsUrl(repository) + "/order-service-1.8.2.jar"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.artifactName").value("order-service-1.8.2.jar"))
            .andExpect(jsonPath("$.uploadName").value("order-service"))
            .andExpect(jsonPath("$.version").value("1.8.2"));
        for (String name :
            new String[] {"order-service-1.8.2", "order-service-1.8", "order-service"}) {
            mockMvc
                .perform(get(artifactsUrl(repository) + "/" + name))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        }
    }

    /** App 和 app 在 TOS 里是两个不同的 Key，在索引里也必须是两个不同的制品。 */
    @Test
    void artifactNamesAreCaseSensitive() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "App", "1.0", at(1));
        givenArtifact(repository, "app", "1.0", at(2));

        mockMvc
            .perform(get(artifactsUrl(repository) + "/App-1.0.jar"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.uploadName").value("App"));
        mockMvc
            .perform(get(artifactsUrl(repository) + "/app-1.0.jar"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.uploadName").value("app"));
        mockMvc
            .perform(get(artifactsUrl(repository) + "/APP-1.0.jar"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        mockMvc
            .perform(get(artifactsUrl(repository)).param("uploadName", "App"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1));
    }

    /** 不可能是制品名的值（这里是非 ASCII 字符）只是查不到，不会变成数据库错误。 */
    @Test
    void impossibleArtifactNameIsNotFound() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "app", "1.0", at(1));

        mockMvc
            .perform(get(artifactsUrl(repository) + "/{artifactName}", "订单服务-1.0.jar"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        mockMvc
            .perform(get(artifactsUrl(repository) + "/{artifactName}", "app 1.0.jar"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
    }

    @Test
    void artifactOfAnotherRepositoryIsNotVisible() throws Exception {
        ArtifactRepositoryEntity first = givenRepository("repo-one", ArtifactRepositoryType.JAVA);
        ArtifactRepositoryEntity second = givenRepository("repo-two", ArtifactRepositoryType.JAVA);
        givenArtifact(first, "app", "1.0", at(1));

        mockMvc
            .perform(get(artifactsUrl(second) + "/app-1.0.jar"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        mockMvc
            .perform(get(artifactsUrl(second)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(0));
    }

    /** 响应不包含 Bucket、对象 Key、ETag 和自增主键。 */
    @Test
    void responsesDoNotExposeStorageDetails() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        upload(repository, "1.8.2", "order-service.jar", bytes("jar"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.length()").value(8))
            .andExpect(jsonPath("$.objectEtag").doesNotExist())
            .andExpect(jsonPath("$.bucket").doesNotExist());

        mockMvc
            .perform(get(artifactsUrl(repository) + "/order-service-1.8.2.jar"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(8))
            .andExpect(jsonPath("$.id").doesNotExist())
            .andExpect(jsonPath("$.objectEtag").doesNotExist())
            .andExpect(jsonPath("$.objectVersionId").doesNotExist())
            .andExpect(jsonPath("$.bucket").doesNotExist())
            .andExpect(jsonPath("$.objectKey").doesNotExist());
        mockMvc
            .perform(get(artifactsUrl(repository)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].length()").value(8))
            .andExpect(jsonPath("$.items[0].objectEtag").doesNotExist());
    }

    /** 查询只读索引：不访问存储。 */
    @Test
    void queriesNeverTouchStorage() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "app", "1.0", at(1));

        mockMvc.perform(get(artifactsUrl(repository))).andExpect(status().isOk());
        mockMvc.perform(get(artifactsUrl(repository) + "/app-1.0.jar")).andExpect(status().isOk());
        mockMvc
            .perform(get(internalUrl(repository) + "/selectable-artifacts").param("limit", "10"))
            .andExpect(status().isOk());
        mockMvc
            .perform(
                get(internalUrl(repository) + "/selectable-artifacts/app-1.0.jar")
                    .param("limit", "10"))
            .andExpect(status().isOk());

        assertEquals(
            0,
            storage().checkBucketCalls()
                + storage().putCalls()
                + storage().headObjectCalls()
                + storage().presignCalls());
    }

    @Test
    void unknownRepositoryIsNotFound() throws Exception {
        mockMvc
            .perform(get("/api/artifacts/repositories/no-such-repository/artifacts"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));
        mockMvc
            .perform(get("/api/artifacts/repositories/no-such-repository/artifacts/app-1.0.jar"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));
    }

    @Test
    void invalidPageParametersAreRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        for (String[] parameter :
            new String[][] {{"page", "0"}, {"page", "-1"}, {"size", "0"}, {"size", "101"}}) {
            mockMvc
                .perform(get(artifactsUrl(repository)).param(parameter[0], parameter[1]))
                .andExpect(status().isBadRequest());
        }
    }

    private List<String> page(ArtifactRepositoryEntity repository, int page, int size, int total)
        throws Exception {
        MvcResult result =
            mockMvc
                .perform(
                    get(artifactsUrl(repository))
                        .param("page", Integer.toString(page))
                        .param("size", Integer.toString(size)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(total))
                .andExpect(jsonPath("$.page").value(page))
                .andExpect(jsonPath("$.size").value(size))
                .andReturn();
        return artifactNames(result);
    }
}
