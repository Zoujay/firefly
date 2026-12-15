package firefly.artifact.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class ArtifactNamesTests {

    @ParameterizedTest
    @ValueSource(
        strings = {
            "order-service-1.8.2.jar",
            "order-service-1.9.0-SNAPSHOT.jar",
            "gateway-0.4.0",
            "report-job-1.0.0.tar.gz",
            "App_1.0",
            "a"
        })
    void acceptsNamesInTheSharedCharacterSet(String name) {
        assertTrue(ArtifactNames.isArtifactName(name));
        assertTrue(ArtifactNames.isUploadName(name));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
        strings = {
            " ",
            "a b",
            "a/b",
            "a\\b",
            "../a",
            "a..b",
            ".a",
            "-a",
            "_a",
            "a?b",
            "a#b",
            "a%2Fb",
            "a\nb",
            "制品"
        })
    void rejectsNamesOutsideTheSharedCharacterSet(String name) {
        assertFalse(ArtifactNames.isArtifactName(name));
        assertFalse(ArtifactNames.isUploadName(name));
    }

    @Test
    void limitsTheLengthOfEachKindOfName() {
        assertTrue(ArtifactNames.isArtifactName("a".repeat(255)));
        assertFalse(ArtifactNames.isArtifactName("a".repeat(256)));
        assertTrue(ArtifactNames.isUploadName("a".repeat(128)));
        assertFalse(ArtifactNames.isUploadName("a".repeat(129)));
        assertTrue(ArtifactNames.isRepositoryId("a".repeat(64)));
        assertFalse(ArtifactNames.isRepositoryId("a".repeat(65)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0b6f2c0e-6f0e-4a55-9d2b-3a1c5f6e7d80", "repo-1", "Repo_1", "1"})
    void acceptsRepositoryIds(String repositoryId) {
        assertTrue(ArtifactNames.isRepositoryId(repositoryId));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "a/b", "a.b", "..", "a b", "a?b", "a%2Fb", "制品库"})
    void rejectsValuesThatCannotBeARepositoryId(String repositoryId) {
        assertFalse(ArtifactNames.isRepositoryId(repositoryId));
    }
}
