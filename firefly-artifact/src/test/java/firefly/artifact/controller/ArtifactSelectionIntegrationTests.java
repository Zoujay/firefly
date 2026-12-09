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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;

/** 只给流水线服务用的"可选制品"和"所选制品"两个接口：最近 N 个制品这个范围怎样算。 */
class ArtifactSelectionIntegrationTests extends ArtifactIntegrationTestSupport {

    // ---- 可选制品 ----

    @Test
    void listsOnlyTheMostRecentArtifactsWithinTheLimit() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        for (int index = 1; index <= 5; index++) {
            givenArtifact(repository, "app", index + ".0", at(index));
        }

        MvcResult result =
            selectable(repository, 3, null, null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repository.id").value(repository.getPublicId()))
                .andExpect(jsonPath("$.repository.name").value("order-artifacts"))
                .andExpect(jsonPath("$.repository.type").value("JAVA"))
                .andExpect(jsonPath("$.limit").value(3))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.items[0].uploadName").value("app"))
                .andExpect(jsonPath("$.items[0].version").value("5.0"))
                .andExpect(jsonPath("$.items[0].sizeBytes").value("app-5.0.jar".length()))
                .andExpect(jsonPath("$.items[0].uploadedAt").value("2026-12-01T00:00:05Z"))
                .andReturn();
        assertEquals(List.of("app-5.0.jar", "app-4.0.jar", "app-3.0.jar"), artifactNames(result));

        // 分页在这个范围之内进行。
        assertEquals(List.of("app-5.0.jar", "app-4.0.jar"), names(repository, 3, null, 1, 2, 3));
        assertEquals(List.of("app-3.0.jar"), names(repository, 3, null, 2, 2, 3));
        assertEquals(List.of(), names(repository, 3, null, 3, 2, 3));
        assertEquals(List.of("app-5.0.jar"), names(repository, 1, null, 1, 20, 1));

        // 制品比 limit 少时全部可选。
        assertEquals(5, names(repository, 100, null, 1, 20, 5).size());

        // 制品库自己的制品列表不受这个范围限制。
        mockMvc
            .perform(get(artifactsUrl(repository)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(5))
            .andExpect(jsonPath("$.items.length()").value(5));
    }

    /** 触发源限定了上传名时，范围只在这个上传名的制品里算。 */
    @Test
    void limitIsAppliedWithinTheUploadName() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "alpha", "1.0", at(1));
        givenArtifact(repository, "alpha", "2.0", at(2));
        givenArtifact(repository, "alpha", "3.0", at(3));
        givenArtifact(repository, "beta", "1.0", at(4));
        givenArtifact(repository, "beta", "2.0", at(5));
        givenArtifact(repository, "beta", "3.0", at(6));

        assertEquals(
            List.of("alpha-3.0.jar", "alpha-2.0.jar"), names(repository, 2, "alpha", 1, 20, 2));
        assertEquals(List.of("alpha-2.0.jar"), names(repository, 2, "alpha", 2, 1, 2));
        assertEquals(
            List.of("beta-3.0.jar", "beta-2.0.jar"), names(repository, 2, null, 1, 20, 2));
        assertEquals(List.of(), names(repository, 2, "no-such-name", 1, 20, 0));
        assertEquals(List.of(), names(repository, 2, "订单服务", 1, 20, 0));
    }

    @Test
    void limitIsRequiredAndPositive() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "app", "1.0", at(1));
        String list = internalUrl(repository) + "/selectable-artifacts";
        String single = list + "/app-1.0.jar";

        for (String url : new String[] {list, single}) {
            mockMvc.perform(get(url)).andExpect(status().isBadRequest());
            mockMvc.perform(get(url).param("limit", "0")).andExpect(status().isBadRequest());
            mockMvc.perform(get(url).param("limit", "-1")).andExpect(status().isBadRequest());
            mockMvc.perform(get(url).param("limit", "many")).andExpect(status().isBadRequest());
            mockMvc.perform(get(url).param("limit", "1")).andExpect(status().isOk());
        }
        mockMvc
            .perform(get(list).param("limit", "1").param("size", "101"))
            .andExpect(status().isBadRequest());
    }

    // ---- 所选制品 ----

    @Test
    void selectedArtifactReturnsItsCurrentInformation() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.9.0-SNAPSHOT");
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", content)
            .andExpect(status().isCreated());

        selected(repository, "order-service-1.9.0-SNAPSHOT.jar", 100, "order-service")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.repository.id").value(repository.getPublicId()))
            .andExpect(jsonPath("$.repository.name").value("order-artifacts"))
            .andExpect(jsonPath("$.repository.type").value("JAVA"))
            .andExpect(jsonPath("$.artifactName").value("order-service-1.9.0-SNAPSHOT.jar"))
            .andExpect(jsonPath("$.uploadName").value("order-service"))
            .andExpect(jsonPath("$.version").value("1.9.0-SNAPSHOT"))
            .andExpect(jsonPath("$.extension").value("jar"))
            .andExpect(jsonPath("$.snapshot").value(true))
            .andExpect(jsonPath("$.sizeBytes").value(content.length))
            .andExpect(jsonPath("$.sha256").value(sha256Hex(content)))
            .andExpect(jsonPath("$.uploadedAt").value("2026-12-08T08:00:00Z"))
            .andExpect(jsonPath("$.objectEtag").doesNotExist());
    }

    /** 第 N 个可以选，第 N+1 个不行。 */
    @Test
    void artifactAtTheEdgeOfTheRangeIsSelectableAndTheNextOneIsNot() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        for (int index = 1; index <= 5; index++) {
            givenArtifact(repository, "app", index + ".0", at(index));
        }

        selected(repository, "app-5.0.jar", 3, null).andExpect(status().isOk());
        selected(repository, "app-3.0.jar", 3, null)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.artifactName").value("app-3.0.jar"));
        selected(repository, "app-2.0.jar", 3, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
        selected(repository, "app-1.0.jar", 3, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));

        selected(repository, "app-5.0.jar", 1, null).andExpect(status().isOk());
        selected(repository, "app-4.0.jar", 1, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
        selected(repository, "app-1.0.jar", 5, null).andExpect(status().isOk());
    }

    /** 范围是收到请求时现算的：再上传一个新制品，原来的第 N 个就出了范围。 */
    @Test
    void uploadingANewArtifactPushesTheOldestOneOutOfTheRange() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        for (String version : new String[] {"1.0", "2.0", "3.0"}) {
            upload(repository, version, "app.jar", bytes("app " + version))
                .andExpect(status().isCreated());
            tick();
        }
        selected(repository, "app-1.0.jar", 3, null).andExpect(status().isOk());

        upload(repository, "4.0", "app.jar", bytes("app 4.0")).andExpect(status().isCreated());

        selected(repository, "app-1.0.jar", 3, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
        selected(repository, "app-2.0.jar", 3, null).andExpect(status().isOk());
        assertEquals(
            List.of("app-4.0.jar", "app-3.0.jar", "app-2.0.jar"),
            names(repository, 3, null, 1, 20, 3));
    }

    /** "最近"按当前内容的上传时间算：范围外的 SNAPSHOT 被覆盖之后回到最前面。 */
    @Test
    void overwrittenSnapshotBecomesSelectableAgain() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        String snapshot = "app-1.0-SNAPSHOT.jar";
        upload(repository, "1.0-SNAPSHOT", "app.jar", bytes("snapshot build 1"))
            .andExpect(status().isCreated());
        tick();
        upload(repository, "2.0", "app.jar", bytes("app 2.0")).andExpect(status().isCreated());
        tick();
        upload(repository, "3.0", "app.jar", bytes("app 3.0")).andExpect(status().isCreated());
        selected(repository, snapshot, 2, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
        tick();

        byte[] rebuilt = bytes("snapshot build 2");
        upload(repository, "1.0-SNAPSHOT", "app.jar", rebuilt).andExpect(status().isOk());

        selected(repository, snapshot, 2, null)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sha256").value(sha256Hex(rebuilt)))
            .andExpect(jsonPath("$.uploadedAt").value("2026-12-08T08:00:03Z"));
        selected(repository, "app-2.0.jar", 2, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
        assertEquals(List.of(snapshot, "app-3.0.jar"), names(repository, 2, null, 1, 20, 2));
    }

    @Test
    void artifactOfAnotherUploadNameIsNotAllowed() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "alpha", "1.0", at(1));
        givenArtifact(repository, "beta", "1.0", at(2));

        selected(repository, "beta-1.0.jar", 100, "alpha")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_NOT_ALLOWED"));
        // 上传名区分大小写。
        selected(repository, "alpha-1.0.jar", 100, "Alpha")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_NOT_ALLOWED"));
        selected(repository, "alpha-1.0.jar", 100, "订单服务")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_NOT_ALLOWED"));
        selected(repository, "alpha-1.0.jar", 100, "alpha").andExpect(status().isOk());
        selected(repository, "beta-1.0.jar", 100, null).andExpect(status().isOk());
    }

    @Test
    void rangeIsCountedWithinTheUploadName() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "alpha", "1.0", at(1));
        givenArtifact(repository, "alpha", "2.0", at(2));
        givenArtifact(repository, "alpha", "3.0", at(3));
        givenArtifact(repository, "beta", "1.0", at(4));
        givenArtifact(repository, "beta", "2.0", at(5));

        // 不限定上传名时，alpha 的制品都排在最近 2 个之外。
        selected(repository, "alpha-3.0.jar", 2, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
        // 限定上传名之后，范围是 alpha 自己的最近 2 个。
        selected(repository, "alpha-3.0.jar", 2, "alpha").andExpect(status().isOk());
        selected(repository, "alpha-2.0.jar", 2, "alpha").andExpect(status().isOk());
        selected(repository, "alpha-1.0.jar", 2, "alpha")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
    }

    /** 别的制品库里有同名的制品，也不会被选中。 */
    @Test
    void sameNamedArtifactInAnotherRepositoryIsNotFound() throws Exception {
        ArtifactRepositoryEntity first = givenRepository("repo-one", ArtifactRepositoryType.JAVA);
        ArtifactRepositoryEntity second = givenRepository("repo-two", ArtifactRepositoryType.JAVA);
        givenArtifact(first, "app", "1.0", at(1));

        selected(second, "app-1.0.jar", 100, null)
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        selected(first, "app-1.0.jar", 100, null).andExpect(status().isOk());
    }

    /** 核对的顺序：制品库、制品、上传名、范围。 */
    @Test
    void checksAreMadeInTheDocumentedOrder() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        givenArtifact(repository, "alpha", "1.0", at(1));
        givenArtifact(repository, "beta", "1.0", at(2));

        mockMvc
            .perform(
                get("/internal/artifacts/repositories/no-such-repository"
                        + "/selectable-artifacts/alpha-1.0.jar")
                    .param("limit", "1"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));
        mockMvc
            .perform(
                get("/internal/artifacts/repositories/no-such-repository/selectable-artifacts")
                    .param("limit", "1"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));
        // 制品不存在：先于上传名的核对。
        selected(repository, "gamma-1.0.jar", 1, "alpha")
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NOT_FOUND"));
        // 上传名不符，同时也在范围之外：报的是上传名。
        selected(repository, "alpha-1.0.jar", 1, "beta")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_NOT_ALLOWED"));
        selected(repository, "alpha-1.0.jar", 1, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_SELECTION_OUT_OF_RANGE"));
    }

    /** 可选制品列表和触发时的校验用的是同一个范围，上传时间相同的制品也不例外。 */
    @Test
    void listAndSelectionAgreeOnTheRange() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        List<String> all = new ArrayList<>();
        // 两两同一时刻上传，中间夹着另一个上传名的制品。
        int[] seconds = {1, 1, 2, 2, 2, 3, 3};
        for (int index = 0; index < seconds.length; index++) {
            String uploadName = index % 3 == 0 ? "beta" : "alpha";
            all.add(
                givenArtifact(repository, uploadName, index + ".0", at(seconds[index]))
                    .getArtifactName());
        }

        for (String uploadName : new String[] {null, "alpha", "beta"}) {
            for (int limit = 1; limit <= all.size() + 1; limit++) {
                List<String> listed = names(repository, limit, uploadName, 1, 100, -1);
                List<String> selectable = new ArrayList<>();
                for (String name : all) {
                    int status =
                        selected(repository, name, limit, uploadName)
                            .andReturn()
                            .getResponse()
                            .getStatus();
                    if (status == 200) {
                        selectable.add(name);
                    }
                }
                assertEquals(
                    listed.stream().sorted().toList(),
                    selectable.stream().sorted().toList(),
                    "limit=" + limit + ", uploadName=" + uploadName);
            }
        }
        // 同一时刻上传的制品，id 更大的排在前面。
        assertEquals(
            List.of("beta-6.0.jar", "alpha-5.0.jar", "alpha-4.0.jar"),
            names(repository, 3, null, 1, 100, 3));
    }

    private ResultActions selectable(
        ArtifactRepositoryEntity repository,
        int limit,
        String uploadName,
        Integer page,
        Integer size)
        throws Exception {
        MockHttpServletRequestBuilder request =
            get(internalUrl(repository) + "/selectable-artifacts")
                .param("limit", Integer.toString(limit));
        if (uploadName != null) {
            request.param("uploadName", uploadName);
        }
        if (page != null) {
            request.param("page", page.toString());
        }
        if (size != null) {
            request.param("size", size.toString());
        }
        return mockMvc.perform(request);
    }

    /** 可选制品接口返回的一页制品名；total 小于 0 时不核对它。 */
    private List<String> names(
        ArtifactRepositoryEntity repository,
        int limit,
        String uploadName,
        int page,
        int size,
        int total)
        throws Exception {
        ResultActions result =
            selectable(repository, limit, uploadName, page, size)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.limit").value(limit));
        if (total >= 0) {
            result.andExpect(jsonPath("$.total").value(total));
        }
        return artifactNames(result.andReturn());
    }

    private ResultActions selected(
        ArtifactRepositoryEntity repository, String artifactName, int limit, String uploadName)
        throws Exception {
        MockHttpServletRequestBuilder request =
            get(internalUrl(repository) + "/selectable-artifacts/" + artifactName)
                .param("limit", Integer.toString(limit));
        if (uploadName != null) {
            request.param("uploadName", uploadName);
        }
        return mockMvc.perform(request);
    }
}
