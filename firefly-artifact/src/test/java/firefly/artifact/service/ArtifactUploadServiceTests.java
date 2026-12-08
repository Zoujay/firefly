package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import firefly.artifact.config.ArtifactProperties;
import firefly.artifact.dao.ArtifactDao;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.storage.ArtifactStorage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;

import java.time.Clock;

/** 上传在读取请求体、访问数据库和访问存储之前就能拒绝的那些情况。 */
@ExtendWith(MockitoExtension.class)
class ArtifactUploadServiceTests {

    private static final String REPOSITORY_ID = "8f6f3c0e-1a55-4c0c-9a51-1b5d3a2f7e10";
    private static final long MAX_SIZE = 1024;

    @Mock
    private ArtifactRepositoryService repositoryService;

    @Mock
    private ArtifactDao artifactDao;

    @Mock
    private ArtifactStorage storage;

    @Mock
    private TransactionTemplate transactionTemplate;

    private ArtifactUploadService uploadService;

    @BeforeEach
    void setUp() {
        ArtifactProperties properties = new ArtifactProperties();
        properties.getUpload().setMaxSize(DataSize.ofBytes(MAX_SIZE));
        uploadService =
            new ArtifactUploadService(
                repositoryService,
                artifactDao,
                storage,
                transactionTemplate,
                Clock.systemUTC(),
                properties);
    }

    @Test
    void rejectsAFileLargerThanTheLimitWithoutReadingIt() {
        ArtifactException exception = uploadRejected("1.0.0", "app.jar", MAX_SIZE + 1, null);

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatus());
        assertEquals(ArtifactErrorCodes.TOO_LARGE, exception.getCode());
        verifyNoInteractions(repositoryService, artifactDao, storage, transactionTemplate);
    }

    /** 正好等于上限的文件不算超限：请求走到了下一步，也就是读取制品库。 */
    @Test
    void acceptsAFileExactlyAtTheLimit() {
        when(repositoryService.requireActive(anyString()))
            .thenThrow(
                new ArtifactException(
                    HttpStatus.NOT_FOUND, ArtifactErrorCodes.REPOSITORY_NOT_FOUND, "not found"));

        ArtifactException exception = uploadRejected("1.0.0", "app.jar", MAX_SIZE, null);

        assertEquals(ArtifactErrorCodes.REPOSITORY_NOT_FOUND, exception.getCode());
        verify(repositoryService).requireActive(REPOSITORY_ID);
        verifyNoInteractions(storage);
    }

    @Test
    void requiresContentLength() {
        ArtifactException exception = uploadRejected("1.0.0", "app.jar", null, null);

        assertEquals(HttpStatus.LENGTH_REQUIRED, exception.getStatus());
        assertEquals(ArtifactErrorCodes.LENGTH_REQUIRED, exception.getCode());
        verifyNoInteractions(repositoryService, artifactDao, storage, transactionTemplate);
    }

    @Test
    void rejectsAnEmptyFile() {
        ArtifactException exception = uploadRejected("1.0.0", "app.jar", 0L, null);

        assertEquals(HttpStatus.LENGTH_REQUIRED, exception.getStatus());
        assertEquals(ArtifactErrorCodes.LENGTH_REQUIRED, exception.getCode());
        verifyNoInteractions(repositoryService, artifactDao, storage, transactionTemplate);
    }

    @Test
    void rejectsAnInvalidVersionBeforeAnythingElse() {
        ArtifactException exception = uploadRejected("1.0.0-snapshot", "app.jar", null, null);

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals(ArtifactErrorCodes.NAME_INVALID, exception.getCode());
        verifyNoInteractions(repositoryService, artifactDao, storage, transactionTemplate);
    }

    /** 格式不对的校验值不可能与算出来的相同，不必等读完请求体再拒绝。 */
    @Test
    void rejectsAMalformedChecksumHeaderWithoutReadingTheBody() {
        for (String header : new String[] {"abc", "A".repeat(64), "g".repeat(64), "a".repeat(63)}) {
            ArtifactException exception = uploadRejected("1.0.0", "app.jar", 10L, header);

            assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
            assertEquals(ArtifactErrorCodes.CHECKSUM_MISMATCH, exception.getCode());
        }
        verifyNoInteractions(repositoryService, artifactDao, storage, transactionTemplate);
    }

    private ArtifactException uploadRejected(
        String version, String fileName, Long contentLength, String sha256) {
        UploadRequest request =
            new UploadRequest(
                REPOSITORY_ID,
                version,
                fileName,
                contentLength,
                sha256,
                () -> fail("The request body must not be opened"));
        return assertThrows(ArtifactException.class, () -> uploadService.upload(request));
    }
}
