package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import firefly.artifact.dto.CreateRepositoryRequest;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactRepositoryType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

/** 新建制品库的字段规则。这一步不访问数据库和存储。 */
class ArtifactRepositoryServiceTests {

    private static final String BUCKET = "firefly-artifacts";

    @ParameterizedTest
    @ValueSource(strings = {"ab", "java-prod", "0a", "a0", "java--prod", "java-prod-"})
    void acceptsValidNames(String name) {
        ArtifactRepositoryService.NewRepository repository =
            ArtifactRepositoryService.validate(
                new CreateRepositoryRequest(name, "JAVA", null, BUCKET));

        assertEquals(name, repository.name());
    }

    @Test
    void nameMayBeUpTo64Characters() {
        String longest = "a".repeat(64);

        assertEquals(
            longest,
            ArtifactRepositoryService.validate(
                    new CreateRepositoryRequest(longest, "JAVA", null, BUCKET))
                .name());
        assertInvalid(new CreateRepositoryRequest("a".repeat(65), "JAVA", null, BUCKET));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
        strings = {
            "",
            "a",
            "Java",
            "JAVA",
            "java_prod",
            "java.prod",
            "java prod",
            "java/prod",
            "-java",
            " java",
            "java\n",
            "制品库",
            "java-prodé"
        })
    void rejectsInvalidNames(String name) {
        assertInvalid(new CreateRepositoryRequest(name, "JAVA", null, BUCKET));
    }

    @ParameterizedTest
    @EnumSource(ArtifactRepositoryType.class)
    void acceptsTheThreeTypes(ArtifactRepositoryType type) {
        ArtifactRepositoryService.NewRepository repository =
            ArtifactRepositoryService.validate(
                new CreateRepositoryRequest("my-repository", type.name(), null, BUCKET));

        assertEquals(type, repository.type());
    }

    /** 类型必须显式给出，没有默认值；NODE 已经从设计里去掉。 */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "java", "Java", " JAVA", "JAVA ", "NODE", "NODEJS", "GO"})
    void rejectsMissingOrUnknownTypes(String type) {
        assertInvalid(new CreateRepositoryRequest("my-repository", type, null, BUCKET));
    }

    @Test
    void descriptionIsOptionalAndLimitedTo512Characters() {
        assertEquals(
            "",
            ArtifactRepositoryService.validate(
                    new CreateRepositoryRequest("my-repository", "JAVA", null, BUCKET))
                .description());
        assertEquals(
            "订单服务的制品",
            ArtifactRepositoryService.validate(
                    new CreateRepositoryRequest("my-repository", "JAVA", "订单服务的制品", BUCKET))
                .description());
        assertEquals(
            512,
            ArtifactRepositoryService.validate(
                    new CreateRepositoryRequest("my-repository", "JAVA", "d".repeat(512), BUCKET))
                .description()
                .length());
        assertInvalid(
            new CreateRepositoryRequest("my-repository", "JAVA", "d".repeat(513), BUCKET));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "firefly-artifacts", "0-0", "a1b"})
    void acceptsValidBucketNames(String bucket) {
        assertEquals(
            bucket,
            ArtifactRepositoryService.validate(
                    new CreateRepositoryRequest("my-repository", "JAVA", null, bucket))
                .bucket());
    }

    @Test
    void bucketNameMayBe3To63Characters() {
        String longest = "b".repeat(63);

        assertEquals(
            longest,
            ArtifactRepositoryService.validate(
                    new CreateRepositoryRequest("my-repository", "JAVA", null, longest))
                .bucket());
        assertInvalid(new CreateRepositoryRequest("my-repository", "JAVA", null, "b".repeat(64)));
        assertInvalid(new CreateRepositoryRequest("my-repository", "JAVA", null, "bb"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
        strings = {
            "",
            "-abc",
            "abc-",
            "Abc",
            "a_b",
            "a.b",
            "a b",
            "a/b",
            "bucket/prefix",
            "tos://bucket",
            "桶名称"
        })
    void rejectsInvalidBucketNames(String bucket) {
        assertInvalid(new CreateRepositoryRequest("my-repository", "JAVA", null, bucket));
    }

    @Test
    void rejectsAMissingRequestBody() {
        assertInvalid(null);
    }

    private static void assertInvalid(CreateRepositoryRequest request) {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> ArtifactRepositoryService.validate(request));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals(ArtifactErrorCodes.REPOSITORY_INVALID, exception.getCode());
    }
}
