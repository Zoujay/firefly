package firefly.artifact.service;

import firefly.artifact.config.ArtifactProperties;
import firefly.artifact.dao.ArtifactDao;
import firefly.artifact.dto.UploadResponse;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.storage.ArtifactStorage;
import firefly.artifact.storage.ArtifactStorageException;
import firefly.artifact.storage.StoredObject;
import firefly.artifact.support.NoTransaction;
import firefly.artifact.support.UtcTime;

import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/**
 * 上传制品：边接收边转存到 TOS，同时计算 SHA-256，成功之后才写索引。
 *
 * <p>这个类有意不做成事务性的。转存一个制品可能要几分钟，期间线程上不能有数据库事务，也不能
 * 占着池化连接；数据库只在转存前的短读取和转存后的短事务里使用。
 *
 * <p>上传不是原子的：先写 TOS，再改索引，两步之间没有保护；判断同名和写入 TOS 之间也没有加锁。
 * 任何一步失败都直接返回错误，不清理也不回滚已经写入 TOS 的对象。由此造成的索引和对象对不上，
 * 在生成下载地址时发现（见 {@link ArtifactDownloadService}）。
 */
@Slf4j
@Service
public class ArtifactUploadService {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    private final ArtifactRepositoryService repositoryService;
    private final ArtifactDao artifactDao;
    private final ArtifactStorage storage;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final long maxSizeBytes;

    /** 同时进行的上传数量。拿不到许可就直接拒绝，不排队。 */
    private final Semaphore uploadPermits;

    public ArtifactUploadService(
        ArtifactRepositoryService repositoryService,
        ArtifactDao artifactDao,
        ArtifactStorage storage,
        TransactionTemplate transactionTemplate,
        Clock clock,
        ArtifactProperties properties) {
        this.repositoryService = repositoryService;
        this.artifactDao = artifactDao;
        this.storage = storage;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.maxSizeBytes = properties.getUpload().getMaxSize().toBytes();
        this.uploadPermits = new Semaphore(properties.getUpload().getMaxConcurrent());
    }

    public UploadResponse upload(UploadRequest request) {
        // 1. 校验请求。这时还没有读取请求体，也没有访问数据库。
        ArtifactNaming.validateFields(request.version(), request.fileName());
        long contentLength = requireContentLength(request.contentLength());
        String expectedSha256 = parseExpectedSha256(request.expectedSha256());
        if (!uploadPermits.tryAcquire()) {
            throw new ArtifactException(
                HttpStatus.TOO_MANY_REQUESTS,
                ArtifactErrorCodes.UPLOAD_BUSY,
                "Too many uploads are in progress, try again later");
        }
        try {
            return transferAndRegister(request, contentLength, expectedSha256);
        } finally {
            uploadPermits.release();
        }
    }

    private UploadResponse transferAndRegister(
        UploadRequest request, long contentLength, String expectedSha256) {
        // 2. 查同名制品（短读取）。结果是 409 时直接返回：不读取请求体，也不向 TOS 写入。
        ArtifactRepositoryEntity repository =
            repositoryService.requireActive(request.repositoryId());
        ArtifactName name =
            ArtifactNaming.resolve(
                repository.getRepositoryType(), request.version(), request.fileName());
        Optional<ArtifactEntity> existing =
            artifactDao.findByRepositoryIdAndArtifactName(
                repository.getId(), name.artifactName());
        existing.ifPresent(artifact -> requireOverwritable(artifact, name));

        // 3. 转存（无事务）。
        NoTransaction.require("Transferring an artifact to storage");
        Transferred transferred = transfer(repository, name, request.body(), contentLength);

        // 4. 核对上传方给的校验值。对象这时已经写进 TOS，失败也不回滚。
        if (expectedSha256 != null && !expectedSha256.equals(transferred.sha256())) {
            throw new ArtifactException(
                HttpStatus.BAD_REQUEST,
                ArtifactErrorCodes.CHECKSUM_MISMATCH,
                "The uploaded content does not match X-Firefly-Sha256");
        }

        // 5. 登记（短事务）。
        UploadResponse response =
            existing.isPresent()
                ? overwrite(existing.get().getId(), transferred)
                : register(repository, name, transferred);
        log.info(
            "Artifact uploaded: repository={}, artifact={}, sizeBytes={}, overwritten={}",
            repository.getRepositoryName(),
            response.artifactName(),
            response.sizeBytes(),
            response.overwritten());
        return response;
    }

    private long requireContentLength(Long contentLength) {
        if (contentLength == null) {
            throw new ArtifactException(
                HttpStatus.LENGTH_REQUIRED,
                ArtifactErrorCodes.LENGTH_REQUIRED,
                "Content-Length is required");
        }
        if (contentLength <= 0) {
            throw new ArtifactException(
                HttpStatus.LENGTH_REQUIRED,
                ArtifactErrorCodes.LENGTH_REQUIRED,
                "Content-Length must be greater than 0: an empty file is not an artifact");
        }
        if (contentLength > maxSizeBytes) {
            throw new ArtifactException(
                HttpStatus.PAYLOAD_TOO_LARGE,
                ArtifactErrorCodes.TOO_LARGE,
                "The file is larger than the upload limit of " + maxSizeBytes + " bytes");
        }
        return contentLength;
    }

    /** 请求没有带 X-Firefly-Sha256 时返回 null。格式不对的值不可能与算出的值相同，直接拒绝。 */
    private static String parseExpectedSha256(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        if (!SHA256_HEX.matcher(value).matches()) {
            throw new ArtifactException(
                HttpStatus.BAD_REQUEST,
                ArtifactErrorCodes.CHECKSUM_MISMATCH,
                "X-Firefly-Sha256 must be 64 lowercase hexadecimal characters");
        }
        return value;
    }

    /** 已有同名制品时，只有上传名和版本都相同的 SNAPSHOT 可以覆盖。 */
    private static void requireOverwritable(ArtifactEntity existing, ArtifactName name) {
        if (!existing.getUploadName().equals(name.uploadName())
            || !existing.getVersion().equals(name.version())) {
            throw new ArtifactException(
                HttpStatus.CONFLICT,
                ArtifactErrorCodes.NAME_CONFLICT,
                "Artifact "
                    + name.artifactName()
                    + " already exists with a different upload name and version");
        }
        if (!existing.isSnapshot()) {
            throw new ArtifactException(
                HttpStatus.CONFLICT,
                ArtifactErrorCodes.ALREADY_EXISTS,
                "Artifact "
                    + name.artifactName()
                    + " already exists; a release version cannot be uploaded again");
        }
    }

    private Transferred transfer(
        ArtifactRepositoryEntity repository,
        ArtifactName name,
        UploadRequest.BodySource bodySource,
        long contentLength) {
        InputStream body;
        try {
            body = bodySource.open();
            if (repository.getRepositoryType().isElfHeaderRequired()) {
                body = requireElfHeader(body, contentLength);
            }
        } catch (IOException exception) {
            throw incomplete(exception);
        }

        UploadStream stream = new UploadStream(body, contentLength);
        String key = ArtifactNaming.objectKey(repository.getRepositoryName(), name.artifactName());
        StoredObject stored;
        try {
            stored = storage.putObject(repository.getBucketName(), key, stream, contentLength);
        } catch (RuntimeException exception) {
            if (stream.sourceFailed()) {
                throw incomplete(exception);
            }
            log.warn(
                "Failed to store artifact: repository={}, artifact={}",
                repository.getRepositoryName(),
                name.artifactName(),
                exception);
            throw storageFailed(
                exception instanceof ArtifactStorageException
                    ? "Failed to store the artifact: " + exception.getMessage()
                    : "Failed to store the artifact",
                exception);
        }
        if (stream.sourceFailed()) {
            throw incomplete(null);
        }
        if (!stream.isComplete()) {
            throw storageFailed("Storage did not consume the whole request body", null);
        }
        return new Transferred(
            stream.count(), stream.sha256Hex(), stored.etag(), stored.versionId());
    }

    /**
     * 读出请求体的前 4 个字节，确认是 ELF 文件头之后再放回去。不是 ELF 时不向 TOS 写入。
     */
    private static InputStream requireElfHeader(InputStream body, long contentLength)
        throws IOException {
        PushbackInputStream pushback = new PushbackInputStream(body, ElfHeader.LENGTH);
        int headLength = (int) Math.min(ElfHeader.LENGTH, contentLength);
        byte[] head = pushback.readNBytes(headLength);
        if (head.length < headLength) {
            throw incomplete(null);
        }
        if (!ElfHeader.matches(head)) {
            throw new ArtifactException(
                HttpStatus.BAD_REQUEST,
                ArtifactErrorCodes.FILE_TYPE_NOT_ALLOWED,
                "GOLANG repositories only accept ELF binaries; build with GOOS=linux");
        }
        pushback.unread(head);
        return pushback;
    }

    private UploadResponse register(
        ArtifactRepositoryEntity repository, ArtifactName name, Transferred transferred) {
        LocalDateTime now = UtcTime.now(clock);
        ArtifactEntity artifact =
            new ArtifactEntity()
                .setRepositoryId(repository.getId())
                .setArtifactName(name.artifactName())
                .setUploadName(name.uploadName())
                .setVersion(name.version())
                .setExtension(name.extension())
                .setSnapshot(name.snapshot())
                .setObjectVersionId(transferred.versionId())
                .setObjectEtag(transferred.etag())
                .setSizeBytes(transferred.sizeBytes())
                .setSha256(transferred.sha256())
                .setUploadedBy("")
                .setUploadedAt(now)
                .setCreatedAt(now)
                .setUpdatedAt(now);
        try {
            return UploadResponse.from(artifactDao.saveAndFlush(artifact), false);
        } catch (DataIntegrityViolationException exception) {
            /*
             * 撞上唯一索引，说明另一个请求刚刚新建了同名制品。正式版本返回 409，SNAPSHOT 改为
             * 更新那一行。这时 TOS 里的对象已经被本次上传写过，属于"同时上传"的已知限制。
             */
            ArtifactEntity current =
                artifactDao
                    .findByRepositoryIdAndArtifactName(repository.getId(), name.artifactName())
                    .orElseThrow(() -> exception);
            requireOverwritable(current, name);
            return overwrite(current.getId(), transferred);
        }
    }

    /** 把这个 SNAPSHOT 的当前内容改成本次上传的。旧值不保留。 */
    private UploadResponse overwrite(Long artifactId, Transferred transferred) {
        ArtifactEntity updated =
            transactionTemplate.execute(
                status -> {
                    ArtifactEntity artifact =
                        artifactDao
                            .findById(artifactId)
                            .orElseThrow(
                                () ->
                                    new IllegalStateException(
                                        "Artifact disappeared while being overwritten: "
                                            + artifactId));
                    LocalDateTime now = UtcTime.now(clock);
                    artifact
                        .setObjectVersionId(transferred.versionId())
                        .setObjectEtag(transferred.etag())
                        .setSizeBytes(transferred.sizeBytes())
                        .setSha256(transferred.sha256())
                        .setUploadedBy("")
                        .setUploadedAt(now)
                        .setUpdatedAt(now);
                    return artifactDao.saveAndFlush(artifact);
                });
        return UploadResponse.from(updated, true);
    }

    private static ArtifactException incomplete(Throwable cause) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST,
            ArtifactErrorCodes.UPLOAD_INCOMPLETE,
            "The request body ended before Content-Length bytes were received",
            cause);
    }

    private static ArtifactException storageFailed(String message, Throwable cause) {
        return new ArtifactException(
            HttpStatus.BAD_GATEWAY, ArtifactErrorCodes.STORAGE_FAILED, message, cause);
    }

    /** 一次转存的结果：大小和 SHA-256 是这里算的，ETag 和 VersionId 取自这一次写入的响应。 */
    private record Transferred(long sizeBytes, String sha256, String etag, String versionId) {

    }
}
