package firefly.artifact.controller;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import firefly.artifact.dto.UploadResponse;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.model.ArtifactRepositoryType;
import firefly.artifact.service.ArtifactUploadService;
import firefly.artifact.service.UploadRequest;
import firefly.artifact.support.ArtifactIntegrationTestSupport;
import firefly.artifact.support.InMemoryArtifactStorage;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

class ArtifactUploadIntegrationTests extends ArtifactIntegrationTestSupport {

    private static final String ARTIFACT = "order-service-1.8.2.jar";

    @Autowired
    private ArtifactUploadService uploadService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void uploadedArtifactIsStoredIndexedAndQueryable() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes of order-service 1.8.2");

        upload(repository, "1.8.2", "order-service.jar", content)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value(ARTIFACT))
            .andExpect(jsonPath("$.uploadName").value("order-service"))
            .andExpect(jsonPath("$.version").value("1.8.2"))
            .andExpect(jsonPath("$.snapshot").value(false))
            .andExpect(jsonPath("$.overwritten").value(false))
            .andExpect(jsonPath("$.sizeBytes").value(content.length))
            .andExpect(jsonPath("$.sha256").value(sha256Hex(content)))
            .andExpect(jsonPath("$.uploadedAt").value("2026-12-08T08:00:00Z"));

        // 对象写在 <制品库名>/<制品名>，内容就是上传的字节。
        InMemoryArtifactStorage.StoredBlob blob =
            storage().object(BUCKET, "order-artifacts/order-service-1.8.2.jar");
        assertNotNull(blob);
        assertArrayEquals(content, blob.content());
        assertEquals(1, storage().objectCount());

        ArtifactEntity artifact = artifact(repository, ARTIFACT);
        assertEquals("order-service", artifact.getUploadName());
        assertEquals("1.8.2", artifact.getVersion());
        assertEquals("jar", artifact.getExtension());
        assertFalse(artifact.isSnapshot());
        assertEquals(content.length, artifact.getSizeBytes());
        assertEquals(sha256Hex(content), artifact.getSha256());
        assertEquals(blob.etag(), artifact.getObjectEtag());
        assertEquals("", artifact.getObjectVersionId());
        assertEquals("", artifact.getUploadedBy());
        assertEquals(LocalDateTime.of(2026, 12, 8, 8, 0), artifact.getUploadedAt());

        mockMvc
            .perform(get(artifactsUrl(repository) + "/" + ARTIFACT))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.artifactName").value(ARTIFACT))
            .andExpect(jsonPath("$.sizeBytes").value(content.length))
            .andExpect(jsonPath("$.sha256").value(sha256Hex(content)));
        mockMvc
            .perform(get(artifactsUrl(repository)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].artifactName").value(ARTIFACT));
    }

    /** 构建工具产出的文件名已经带着版本号时，得到的是同一个制品名，不会把版本号拼两次。 */
    @Test
    void fileNameWithAndWithoutTheVersionNameTheSameArtifact() throws Exception {
        ArtifactRepositoryEntity first = givenRepository("repo-one", ArtifactRepositoryType.JAVA);
        ArtifactRepositoryEntity second = givenRepository("repo-two", ArtifactRepositoryType.JAVA);

        upload(first, "1.8.2", "order-service.jar", bytes("a"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value(ARTIFACT));
        upload(second, "1.8.2", "order-service-1.8.2.jar", bytes("a"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value(ARTIFACT))
            .andExpect(jsonPath("$.uploadName").value("order-service"));

        // 在同一个制品库里，第二种写法撞上的就是第一种写法传上去的那个制品。
        upload(first, "1.8.2", "order-service-1.8.2.jar", bytes("a"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_ALREADY_EXISTS"));
        // 两个制品库各有各的目录，同名的制品互不影响。
        assertNotNull(storage().object(BUCKET, "repo-one/" + ARTIFACT));
        assertNotNull(storage().object(BUCKET, "repo-two/" + ARTIFACT));
        assertEquals(2, storage().objectCount());
    }

    @Test
    void javaRepositoryRejectsOtherFileTypes() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        upload(repository, "1.8.2", "order-service.tar.gz", bytes("tarball"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));
        upload(repository, "1.8.2", "order-service", elfBinary("binary"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));

        assertNothingStored();
    }

    @Test
    void javaRepositoryAcceptsJarAndWar() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        upload(repository, "2.0", "admin.jar", bytes("jar"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value("admin-2.0.jar"));
        // 扩展名不同就是不同的制品。
        upload(repository, "2.0", "admin.war", bytes("war"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value("admin-2.0.war"));

        assertEquals("war", artifact(repository, "admin-2.0.war").getExtension());
        assertEquals(2, artifactDao.countByRepositoryId(repository.getId()));
    }

    @Test
    void pythonRepositoryRejectsOtherFileTypes() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("report-artifacts", ArtifactRepositoryType.PYTHON);

        upload(repository, "1.0.0", "report-job.jar", bytes("jar"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));
        upload(repository, "1.0.0", "report-job.whl", bytes("wheel"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));

        assertNothingStored();
    }

    @Test
    void pythonRepositoryAcceptsTarGzAndZip() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("report-artifacts", ArtifactRepositoryType.PYTHON);

        upload(repository, "1.0.0", "report-job.tar.gz", bytes("tarball"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value("report-job-1.0.0.tar.gz"))
            .andExpect(jsonPath("$.uploadName").value("report-job"));
        upload(repository, "1.0.0-SNAPSHOT", "report-job.zip", bytes("zip"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value("report-job-1.0.0-SNAPSHOT.zip"))
            .andExpect(jsonPath("$.snapshot").value(true));

        assertEquals("tar.gz", artifact(repository, "report-job-1.0.0.tar.gz").getExtension());
        assertNotNull(storage().object(BUCKET, "report-artifacts/report-job-1.0.0.tar.gz"));
    }

    @Test
    void golangRepositoryRejectsFilesWithAnExtension() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("gateway-artifacts", ArtifactRepositoryType.GOLANG);

        upload(repository, "0.4.0", "gateway.tar.gz", elfBinary("binary"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));
        upload(repository, "0.4.0", "gateway.exe", elfBinary("binary"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));

        assertNothingStored();
    }

    /** 文件名没问题，但内容不是 Linux 上能运行的二进制：读完前 4 个字节就拒绝，不向存储写入。 */
    @Test
    void golangRepositoryRejectsContentThatIsNotElf() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("gateway-artifacts", ArtifactRepositoryType.GOLANG);
        byte[] machO = {(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE, 7, 0, 0, 1, 3, 0};

        upload(repository, "0.4.0", "gateway", machO)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));
        upload(repository, "0.4.0", "gateway", new byte[] {'M', 'Z', (byte) 0x90, 0, 3})
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));
        // 不足 4 个字节的文件不可能是 ELF。
        upload(repository, "0.4.0", "gateway", new byte[] {0x7F, 'E'})
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_FILE_TYPE_NOT_ALLOWED"));

        assertNothingStored();
    }

    @Test
    void golangRepositoryAcceptsElfBinaries() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("gateway-artifacts", ArtifactRepositoryType.GOLANG);
        byte[] binary = elfBinary("the rest of the gateway binary");

        upload(repository, "0.4.0", "gateway", binary)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value("gateway-0.4.0"))
            .andExpect(jsonPath("$.uploadName").value("gateway"))
            .andExpect(jsonPath("$.sizeBytes").value(binary.length))
            .andExpect(jsonPath("$.sha256").value(sha256Hex(binary)));

        // 检查文件头时读出的 4 个字节没有丢：存下来的和算校验值的都是完整的文件。
        assertArrayEquals(
            binary, storage().object(BUCKET, "gateway-artifacts/gateway-0.4.0").content());
        assertEquals("", artifact(repository, "gateway-0.4.0").getExtension());
    }

    /** 正式版本不可变：再次上传时不读取请求体，不访问存储，原制品和它的对象都不变。 */
    @Test
    void releaseCannotBeUploadedAgain() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] original = bytes("the released content");
        upload(repository, "1.8.2", "order-service.jar", original)
            .andExpect(status().isCreated());
        ArtifactEntity before = artifact(repository, ARTIFACT);
        tick();

        upload(repository, "1.8.2", "order-service.jar", bytes("something else entirely"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_ALREADY_EXISTS"));
        // 内容完全相同也不行。
        upload(repository, "1.8.2", "order-service.jar", original)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_ALREADY_EXISTS"));

        AtomicBoolean bodyOpened = new AtomicBoolean();
        ArtifactException exception =
            assertThrows(
                ArtifactException.class,
                () ->
                    uploadService.upload(
                        new UploadRequest(
                            repository.getPublicId(),
                            "1.8.2",
                            "order-service.jar",
                            5L,
                            null,
                            () -> {
                                bodyOpened.set(true);
                                return new ByteArrayInputStream(new byte[5]);
                            })));
        assertEquals(ArtifactErrorCodes.ALREADY_EXISTS, exception.getCode());
        assertFalse(bodyOpened.get(), "The request body must not be read");

        assertEquals(1, storage().putCalls());
        assertArrayEquals(
            original, storage().object(BUCKET, objectKey(repository, ARTIFACT)).content());
        ArtifactEntity after = artifact(repository, ARTIFACT);
        assertEquals(before.getId(), after.getId());
        assertEquals(before.getSha256(), after.getSha256());
        assertEquals(before.getSizeBytes(), after.getSizeBytes());
        assertEquals(before.getObjectEtag(), after.getObjectEtag());
        assertEquals(before.getUploadedAt(), after.getUploadedAt());
        assertEquals(before.getUpdatedAt(), after.getUpdatedAt());
        assertEquals(1, artifactDao.countByRepositoryId(repository.getId()));
    }

    /** SNAPSHOT 原地覆盖：同一个 Key，同一行，内容和索引里描述内容的字段都是新的。 */
    @Test
    void snapshotIsOverwrittenInPlace() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        String name = "order-service-1.9.0-SNAPSHOT.jar";
        byte[] first = bytes("snapshot build 1");
        byte[] second = bytes("snapshot build 2, a little longer");
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", first)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value(name))
            .andExpect(jsonPath("$.snapshot").value(true))
            .andExpect(jsonPath("$.overwritten").value(false));
        ArtifactEntity before = artifact(repository, name);
        tick();

        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", second)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.artifactName").value(name))
            .andExpect(jsonPath("$.snapshot").value(true))
            .andExpect(jsonPath("$.overwritten").value(true))
            .andExpect(jsonPath("$.sizeBytes").value(second.length))
            .andExpect(jsonPath("$.sha256").value(sha256Hex(second)))
            .andExpect(jsonPath("$.uploadedAt").value("2026-12-08T08:00:01Z"));

        InMemoryArtifactStorage.StoredBlob blob =
            storage().object(BUCKET, objectKey(repository, name));
        assertArrayEquals(second, blob.content());
        assertEquals(1, storage().objectCount());

        assertEquals(1, artifactDao.countByRepositoryId(repository.getId()));
        ArtifactEntity after = artifact(repository, name);
        assertEquals(before.getId(), after.getId());
        assertEquals(second.length, after.getSizeBytes());
        assertEquals(sha256Hex(second), after.getSha256());
        assertEquals(blob.etag(), after.getObjectEtag());
        assertNotEquals(before.getObjectEtag(), after.getObjectEtag());
        assertEquals(before.getUploadedAt().plusSeconds(1), after.getUploadedAt());
        assertEquals(before.getCreatedAt(), after.getCreatedAt());
        assertEquals(after.getUploadedAt(), after.getUpdatedAt());

        // 列表和详情从此只看到新内容。
        mockMvc
            .perform(get(artifactsUrl(repository) + "/" + name))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sha256").value(sha256Hex(second)))
            .andExpect(jsonPath("$.uploadedAt").value("2026-12-08T08:00:01Z"));

        // 文件名带着版本号再传一次，覆盖的仍然是这个制品。
        tick();
        upload(repository, "1.9.0-SNAPSHOT", "order-service-1.9.0-SNAPSHOT.jar", first)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overwritten").value(true));
        assertEquals(1, artifactDao.countByRepositoryId(repository.getId()));
        assertEquals(1, storage().objectCount());
        assertEquals(3, storage().putCalls());
    }

    /** a-1 加 2-SNAPSHOT，与 a 加 1-2-SNAPSHOT，拼出来都是 a-1-2-SNAPSHOT.jar：不覆盖，返回冲突。 */
    @Test
    void sameArtifactNameFromADifferentSplitIsAConflict() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        String name = "a-1-2-SNAPSHOT.jar";
        byte[] original = bytes("upload name a-1, version 2-SNAPSHOT");
        upload(repository, "2-SNAPSHOT", "a-1.jar", original)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactName").value(name))
            .andExpect(jsonPath("$.uploadName").value("a-1"));
        ArtifactEntity before = artifact(repository, name);
        tick();

        upload(repository, "1-2-SNAPSHOT", "a.jar", bytes("upload name a, version 1-2-SNAPSHOT"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NAME_CONFLICT"));

        assertEquals(1, storage().putCalls());
        assertArrayEquals(
            original, storage().object(BUCKET, objectKey(repository, name)).content());
        ArtifactEntity after = artifact(repository, name);
        assertEquals("a-1", after.getUploadName());
        assertEquals("2-SNAPSHOT", after.getVersion());
        assertEquals(before.getSha256(), after.getSha256());
        assertEquals(before.getUploadedAt(), after.getUploadedAt());
        assertEquals(1, artifactDao.countByRepositoryId(repository.getId()));
    }

    @Test
    void storageIsNeverCalledInsideATransaction() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        upload(repository, "1.8.2", "order-service.jar", bytes("release"))
            .andExpect(status().isCreated());
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", bytes("snapshot 1"))
            .andExpect(status().isCreated());
        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", bytes("snapshot 2"))
            .andExpect(status().isOk());

        assertEquals(3, storage().putCalls());
        assertEquals(List.of(), storage().callsInsideTransaction());
    }

    /** 入口处的断言：有人把上传包进事务里调用时，在访问存储之前就失败。 */
    @Test
    void uploadRefusesToRunInsideATransaction() {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        UploadRequest request =
            new UploadRequest(
                repository.getPublicId(),
                "1.8.2",
                "order-service.jar",
                3L,
                null,
                () -> new ByteArrayInputStream(new byte[3]));

        IllegalStateException exception =
            assertThrows(
                IllegalStateException.class,
                () -> transactionTemplate.execute(status -> uploadService.upload(request)));

        assertTrue(exception.getMessage().contains("no transaction"));
        assertNothingStored();
    }

    @Test
    void uploadsBeyondTheConcurrencyLimitAreRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("jar");
        // 配置的上限是同时 4 个。让 4 个上传都停在写入存储的那一步。
        storage().blockPuts(4);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Future<UploadResponse>> running = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                String fileName = "app" + index + ".jar";
                running.add(
                    executor.submit(
                        () ->
                            uploadService.upload(
                                new UploadRequest(
                                    repository.getPublicId(),
                                    "1.0.0",
                                    fileName,
                                    (long) content.length,
                                    null,
                                    () -> new ByteArrayInputStream(content)))));
            }
            assertTrue(storage().awaitBlockedPuts(Duration.ofSeconds(20)));

            // 第 5 个直接被拒绝，不排队。
            upload(repository, "1.0.0", "one-too-many.jar", content)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("ARTIFACT_UPLOAD_BUSY"));
            assertEquals(4, storage().putCalls());

            storage().releasePuts();
            for (Future<UploadResponse> upload : running) {
                assertFalse(upload.get(20, TimeUnit.SECONDS).overwritten());
            }
        } finally {
            storage().releasePuts();
            executor.shutdownNow();
        }

        // 前面的上传结束之后名额空出来了，包括被拒绝的那一次也没有占着名额。
        upload(repository, "1.0.0", "one-too-many.jar", content).andExpect(status().isCreated());
        assertEquals(5, artifactDao.countByRepositoryId(repository.getId()));
        assertEquals(List.of(), storage().callsInsideTransaction());
    }

    /** 失败的上传也要归还名额。 */
    @Test
    void failedUploadsReleaseTheirPermits() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        storage().failPut();
        for (int index = 0; index < 6; index++) {
            upload(repository, "1.0.0", "app.jar", bytes("jar"))
                .andExpect(status().isBadGateway());
        }
        storage().reset();

        upload(repository, "1.0.0", "app.jar", bytes("jar")).andExpect(status().isCreated());
    }

    @Test
    void contentLengthIsRequired() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        mockMvc
            .perform(
                put(uploadUrl(repository, "1.8.2", "order-service.jar"))
                    .header("Transfer-Encoding", "chunked")
                    .content(bytes("jar")))
            .andExpect(status().isLengthRequired())
            .andExpect(jsonPath("$.code").value("ARTIFACT_LENGTH_REQUIRED"));
        mockMvc
            .perform(put(uploadUrl(repository, "1.8.2", "order-service.jar")))
            .andExpect(status().isLengthRequired())
            .andExpect(jsonPath("$.code").value("ARTIFACT_LENGTH_REQUIRED"));

        assertNothingStored();
    }

    /** 超过上限的文件在读取请求体之前就被拒绝。配置的上限是 1 GiB。 */
    @Test
    void fileLargerThanTheLimitIsRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        long limit = 1024L * 1024 * 1024;

        mockMvc
            .perform(
                put(uploadUrl(repository, "1.8.2", "order-service.jar"))
                    .header("Content-Length", Long.toString(limit + 1))
                    .content(bytes("only the header claims to be large")))
            .andExpect(status().isPayloadTooLarge())
            .andExpect(jsonPath("$.code").value("ARTIFACT_TOO_LARGE"));

        assertNothingStored();
    }

    /** 实际收到的字节数比 Content-Length 少：上传失败，索引不变。 */
    @Test
    void bodyShorterThanContentLengthIsIncomplete() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        mockMvc
            .perform(
                put(uploadUrl(repository, "1.8.2", "order-service.jar"))
                    .header("Content-Length", "100")
                    .content(bytes("ten bytes!")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_UPLOAD_INCOMPLETE"));

        assertEquals(0, artifactDao.count());
    }

    @Test
    void checksumHeaderIsVerified() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        byte[] content = bytes("the bytes that were sent");

        mockMvc
            .perform(
                put(uploadUrl(repository, "1.8.2", "order-service.jar"))
                    .header("X-Firefly-Sha256", sha256Hex(bytes("the bytes that were meant")))
                    .content(content))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_CHECKSUM_MISMATCH"));
        // 索引里没有这个制品；已经写进存储的对象不回滚（设计文档 7.7 的已知限制）。
        assertEquals(0, artifactDao.count());
        assertEquals(1, storage().objectCount());

        // 重新上传同名制品时把留下的对象覆盖掉。
        mockMvc
            .perform(
                put(uploadUrl(repository, "1.8.2", "order-service.jar"))
                    .header("X-Firefly-Sha256", sha256Hex(content))
                    .content(content))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.sha256").value(sha256Hex(content)));
        assertEquals(1, storage().objectCount());
        assertArrayEquals(
            content, storage().object(BUCKET, objectKey(repository, ARTIFACT)).content());
    }

    /** 格式不对的校验值在读取请求体之前就被拒绝。 */
    @Test
    void malformedChecksumHeaderIsRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        mockMvc
            .perform(
                put(uploadUrl(repository, "1.8.2", "order-service.jar"))
                    .header("X-Firefly-Sha256", "not-a-sha256")
                    .content(bytes("jar")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_CHECKSUM_MISMATCH"));

        assertNothingStored();
    }

    @Test
    void storageFailureIsABadGatewayAndNothingIsIndexed() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        storage().failPut();

        upload(repository, "1.8.2", "order-service.jar", bytes("jar"))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.code").value("ARTIFACT_STORAGE_FAILED"))
            .andExpect(
                jsonPath("$.message")
                    .value(
                        "Failed to store the artifact: TOS PutObject failed: status=500,"
                            + " code=InternalError, requestId=fake-request"));

        assertEquals(0, artifactDao.count());
    }

    @Test
    void invalidVersionOrFileNameIsRejected() throws Exception {
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);

        upload(repository, "1.9.0-snapshot", "order-service.jar", bytes("jar"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NAME_INVALID"));
        upload(repository, "1.8.2", "order service.jar", bytes("jar"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NAME_INVALID"));
        upload(repository, "1".repeat(65), "order-service.jar", bytes("jar"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("ARTIFACT_NAME_INVALID"));

        assertNothingStored();
    }

    @Test
    void unknownRepositoryIsNotFound() throws Exception {
        mockMvc
            .perform(
                put("/api/artifacts/repositories/no-such-repository/uploads/1.8.2/app.jar")
                    .content(bytes("jar")))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ARTIFACT_REPOSITORY_NOT_FOUND"));

        assertNothingStored();
    }

    /** Bucket 开启了版本控制时，索引记下这一次写入得到的 VersionId。 */
    @Test
    void versionIdOfAVersionedBucketIsRecorded() throws Exception {
        storage().enableVersioning(BUCKET);
        ArtifactRepositoryEntity repository =
            givenRepository("order-artifacts", ArtifactRepositoryType.JAVA);
        String name = "order-service-1.9.0-SNAPSHOT.jar";

        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", bytes("build 1"))
            .andExpect(status().isCreated());
        assertEquals("v1", artifact(repository, name).getObjectVersionId());

        upload(repository, "1.9.0-SNAPSHOT", "order-service.jar", bytes("build 2"))
            .andExpect(status().isOk());
        assertEquals("v2", artifact(repository, name).getObjectVersionId());
    }

    private void assertNothingStored() {
        assertEquals(0, storage().putCalls());
        assertEquals(0, storage().objectCount());
        assertEquals(0, artifactDao.count());
        assertNull(storage().object(BUCKET, "order-artifacts/" + ARTIFACT));
    }
}
