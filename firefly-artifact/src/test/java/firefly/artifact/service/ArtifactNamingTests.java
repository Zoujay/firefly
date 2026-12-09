package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactRepositoryType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

class ArtifactNamingTests {

    /** 设计文档 7.2 示例表里能上传的每一行：类型、文件名、版本、上传名、扩展名、制品名、可覆盖。 */
    @ParameterizedTest
    @CsvSource({
        "JAVA, order-service.jar, 1.8.2, order-service, jar, order-service-1.8.2.jar, false",
        "JAVA, order-service-1.8.2.jar, 1.8.2, order-service, jar, order-service-1.8.2.jar, false",
        "JAVA, order-service.jar, 1.9.0-SNAPSHOT, order-service, jar,"
            + " order-service-1.9.0-SNAPSHOT.jar, true",
        "JAVA, admin.war, 2.0, admin, war, admin-2.0.war, false",
        "GOLANG, gateway, 0.4.0, gateway, '', gateway-0.4.0, false",
        "PYTHON, report-job.tar.gz, 1.0.0, report-job, tar.gz, report-job-1.0.0.tar.gz, false",
        "PYTHON, report-job.zip, 1.0.0-SNAPSHOT, report-job, zip,"
            + " report-job-1.0.0-SNAPSHOT.zip, true"
    })
    void resolvesTheExamplesOfTheDesignDocument(
        ArtifactRepositoryType type,
        String fileName,
        String version,
        String uploadName,
        String extension,
        String artifactName,
        boolean snapshot) {
        ArtifactName name = ArtifactNaming.resolve(type, version, fileName);

        assertEquals(uploadName, name.uploadName());
        assertEquals(version, name.version());
        assertEquals(extension, name.extension());
        assertEquals(artifactName, name.artifactName());
        assertEquals(snapshot, name.snapshot());
    }

    /** 设计文档 7.2 示例表里被拒绝的两行，以及每种类型不接受的其他文件名。 */
    @ParameterizedTest
    @CsvSource({
        "JAVA, order-service.tar.gz, 1.8.2",
        "GOLANG, gateway.tar.gz, 0.4.0",
        "JAVA, order-service, 1.8.2",
        "JAVA, order-service.zip, 1.8.2",
        "JAVA, order-service.jar.sha1, 1.8.2",
        "JAVA, jar, 1.8.2",
        "GOLANG, gateway.exe, 0.4.0",
        "GOLANG, gateway.jar, 0.4.0",
        "GOLANG, gate.way, 0.4.0",
        "PYTHON, report-job.jar, 1.0.0",
        "PYTHON, report-job.tgz, 1.0.0",
        "PYTHON, report-job.gz, 1.0.0",
        "PYTHON, report-job.tar, 1.0.0",
        "PYTHON, report-job.whl, 1.0.0",
        "PYTHON, report-job, 1.0.0"
    })
    void rejectsFilesTheRepositoryTypeDoesNotAccept(
        ArtifactRepositoryType type, String fileName, String version) {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> ArtifactNaming.resolve(type, version, fileName));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals(ArtifactErrorCodes.FILE_TYPE_NOT_ALLOWED, exception.getCode());
    }

    /** 扩展名只认小写。 */
    @ParameterizedTest
    @CsvSource({
        "JAVA, order-service.JAR",
        "JAVA, order-service.Jar",
        "JAVA, admin.WAR",
        "PYTHON, report-job.TAR.GZ",
        "PYTHON, report-job.tar.GZ",
        "PYTHON, report-job.ZIP"
    })
    void extensionsAreCaseSensitive(ArtifactRepositoryType type, String fileName) {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> ArtifactNaming.resolve(type, "1.0.0", fileName));

        assertEquals(ArtifactErrorCodes.FILE_TYPE_NOT_ALLOWED, exception.getCode());
    }

    @Test
    void tarGzIsMatchedAsOneExtension() {
        ArtifactName name =
            ArtifactNaming.resolve(ArtifactRepositoryType.PYTHON, "1.0.0", "report.job.tar.gz");

        assertEquals("tar.gz", name.extension());
        assertEquals("report.job", name.uploadName());
        assertEquals("report.job-1.0.0.tar.gz", name.artifactName());
    }

    /** 文件名末尾已经带着同一个版本号时去掉它；只去一次，而且只去和本次版本相同的。 */
    @ParameterizedTest
    @CsvSource({
        "JAVA, order-service-1.8.2.jar, 1.8.2, order-service, order-service-1.8.2.jar",
        "JAVA, app-1.0-1.0.jar, 1.0, app-1.0, app-1.0-1.0.jar",
        "JAVA, app-1.0.jar, 2.0, app-1.0, app-1.0-2.0.jar",
        "JAVA, app-1.9.0-SNAPSHOT.jar, 1.9.0-SNAPSHOT, app, app-1.9.0-SNAPSHOT.jar",
        "JAVA, app1.0.jar, 1.0, app1.0, app1.0-1.0.jar",
        "GOLANG, gateway-0.4.0, 0.4.0, gateway, gateway-0.4.0",
        "PYTHON, report-job-1.0.0.tar.gz, 1.0.0, report-job, report-job-1.0.0.tar.gz"
    })
    void stripsATrailingVersionFromTheFileName(
        ArtifactRepositoryType type,
        String fileName,
        String version,
        String uploadName,
        String artifactName) {
        ArtifactName name = ArtifactNaming.resolve(type, version, fileName);

        assertEquals(uploadName, name.uploadName());
        assertEquals(artifactName, name.artifactName());
    }

    /** GOLANG 库去掉版本号之后剩下的上传名里还有点，就当作带了扩展名。 */
    @Test
    void golangUploadNameMustNotContainADotAfterStrippingTheVersion() {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () ->
                    ArtifactNaming.resolve(
                        ArtifactRepositoryType.GOLANG, "0.5.0", "gateway-0.4.0"));

        assertEquals(ArtifactErrorCodes.FILE_TYPE_NOT_ALLOWED, exception.getCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.9.0-SNAPSHOT", "SNAPSHOT-1-SNAPSHOT", "0-SNAPSHOT"})
    void versionsEndingWithUpperCaseSnapshotAreSnapshots(String version) {
        ArtifactName name =
            ArtifactNaming.resolve(ArtifactRepositoryType.JAVA, version, "order-service.jar");

        assertTrue(name.snapshot());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.9.0", "1.9.0-RC1", "1.9.0-SNAP", "2026.12.08-build.7"})
    void otherVersionsAreReleases(String version) {
        ArtifactName name =
            ArtifactNaming.resolve(ArtifactRepositoryType.JAVA, version, "order-service.jar");

        assertFalse(name.snapshot());
    }

    /** 版本里提到 snapshot 却没有正好以大写的 -SNAPSHOT 结尾时拒绝，免得传成不能覆盖的正式版本。 */
    @ParameterizedTest
    @ValueSource(
        strings = {
            "1.9.0-snapshot",
            "1.9.0-Snapshot",
            "1.9.0-SNAPSHOt",
            "1.9.0.SNAPSHOT",
            "1.9.0_SNAPSHOT",
            "1.9.0SNAPSHOT",
            "SNAPSHOT",
            "1.9.0-SNAPSHOT-2",
            "snapshot-1.9.0"
        })
    void rejectsVersionsThatMisspellSnapshot(String version) {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () -> ArtifactNaming.validateFields(version, "order-service.jar"));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "",
            " ",
            "1.0 ",
            " 1.0",
            "1 0",
            "1..0",
            "..",
            ".1.0",
            "-1.0",
            "_1.0",
            "1.0/2",
            "1.0\\2",
            "1.0\t",
            "1.0\n",
            "1.0\u0000",
            "1.0+build",
            "1.0@x",
            "版本1",
            "1.0%2F"
        })
    void rejectsInvalidVersions(String version) {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () -> ArtifactNaming.validateFields(version, "order-service.jar"));

        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "",
            " ",
            "order service.jar",
            "order-service..jar",
            "../order-service.jar",
            ".order-service.jar",
            "-order-service.jar",
            "dir/order-service.jar",
            "order-service.jar\n",
            "order-service\u0007.jar",
            "订单服务.jar",
            "order-service(1).jar"
        })
    void rejectsInvalidFileNames(String fileName) {
        ArtifactException exception =
            assertThrows(
                ArtifactException.class, () -> ArtifactNaming.validateFields("1.0.0", fileName));

        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
    }

    @Test
    void rejectsMissingVersionAndFileName() {
        assertEquals(
            ArtifactErrorCodes.NAME_INVALID,
            assertThrows(
                    ArtifactException.class, () -> ArtifactNaming.validateFields(null, "a.jar"))
                .getCode());
        assertEquals(
            ArtifactErrorCodes.NAME_INVALID,
            assertThrows(
                    ArtifactException.class, () -> ArtifactNaming.validateFields("1.0", null))
                .getCode());
    }

    @Test
    void versionMayBeUpTo64Characters() {
        assertDoesNotThrow(() -> ArtifactNaming.validateFields("1".repeat(64), "a.jar"));

        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () -> ArtifactNaming.validateFields("1".repeat(65), "a.jar"));
        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
    }

    @Test
    void fileNameMayBeUpTo255Characters() {
        assertDoesNotThrow(() -> ArtifactNaming.validateFields("1.0", "a".repeat(255)));

        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () -> ArtifactNaming.validateFields("1.0", "a".repeat(256)));
        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
    }

    @Test
    void uploadNameMayBeUpTo128Characters() {
        ArtifactName longest =
            ArtifactNaming.resolve(
                ArtifactRepositoryType.JAVA, "1.0", "a".repeat(128) + ".jar");
        assertEquals("a".repeat(128), longest.uploadName());

        // 文件名带着版本号时，上传名按去掉版本号之后的长度算。
        ArtifactName versioned =
            ArtifactNaming.resolve(
                ArtifactRepositoryType.JAVA, "1.0", "a".repeat(128) + "-1.0.jar");
        assertEquals("a".repeat(128), versioned.uploadName());

        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () ->
                    ArtifactNaming.resolve(
                        ArtifactRepositoryType.JAVA, "1.0", "a".repeat(129) + ".jar"));
        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
    }

    /** 最长的上传名、版本和扩展名拼出来的制品名仍然放得进 artifact_name 列。 */
    @Test
    void theLongestArtifactNameFitsTheColumn() {
        ArtifactName name =
            ArtifactNaming.resolve(
                ArtifactRepositoryType.PYTHON,
                "1".repeat(64),
                "a".repeat(128) + ".tar.gz");

        assertEquals(128 + 1 + 64 + 1 + 6, name.artifactName().length());
        assertTrue(name.artifactName().length() <= ArtifactNaming.MAX_ARTIFACT_NAME_LENGTH);
        assertTrue(ArtifactNaming.isValidArtifactName(name.artifactName()));
    }

    /** 不同的上传名和版本可以拼出同一个制品名；是否冲突由上传流程按 7.3 判断。 */
    @Test
    void differentUploadNamesAndVersionsCanProduceTheSameArtifactName() {
        ArtifactName first =
            ArtifactNaming.resolve(ArtifactRepositoryType.JAVA, "2-SNAPSHOT", "a-1.jar");
        ArtifactName second =
            ArtifactNaming.resolve(ArtifactRepositoryType.JAVA, "1-2-SNAPSHOT", "a.jar");

        assertEquals("a-1-2-SNAPSHOT.jar", first.artifactName());
        assertEquals(first.artifactName(), second.artifactName());
        assertEquals("a-1", first.uploadName());
        assertEquals("a", second.uploadName());
    }

    @Test
    void differentExtensionsAreDifferentArtifacts() {
        assertEquals(
            "admin-2.0.jar",
            ArtifactNaming.resolve(ArtifactRepositoryType.JAVA, "2.0", "admin.jar")
                .artifactName());
        assertEquals(
            "admin-2.0.war",
            ArtifactNaming.resolve(ArtifactRepositoryType.JAVA, "2.0", "admin.war")
                .artifactName());
    }

    @Test
    void objectKeyIsRepositoryNameSlashArtifactName() {
        assertEquals(
            "order-artifacts/order-service-1.8.2.jar",
            ArtifactNaming.objectKey("order-artifacts", "order-service-1.8.2.jar"));
    }

    @Test
    void recognisesStringsThatCannotBeNames() {
        assertTrue(ArtifactNaming.isValidUploadName("order-service"));
        assertTrue(ArtifactNaming.isValidUploadName("a".repeat(128)));
        assertFalse(ArtifactNaming.isValidUploadName("a".repeat(129)));
        assertFalse(ArtifactNaming.isValidUploadName("订单服务"));
        assertFalse(ArtifactNaming.isValidUploadName(""));
        assertFalse(ArtifactNaming.isValidUploadName(null));

        assertTrue(ArtifactNaming.isValidArtifactName("order-service-1.8.2.jar"));
        assertTrue(ArtifactNaming.isValidArtifactName("a".repeat(255)));
        assertFalse(ArtifactNaming.isValidArtifactName("a".repeat(256)));
        assertFalse(ArtifactNaming.isValidArtifactName("../order-service-1.8.2.jar"));
        assertFalse(ArtifactNaming.isValidArtifactName("订单-1.0.jar"));
        assertFalse(ArtifactNaming.isValidArtifactName(null));
    }
}
