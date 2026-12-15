package firefly.artifact.service;

import firefly.artifact.config.ArtifactProperties;
import firefly.artifact.dto.DownloadUrlResponse;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.storage.ArtifactStorage;
import firefly.artifact.storage.ArtifactStorageException;
import firefly.artifact.storage.ObjectMetadata;
import firefly.artifact.storage.PresignedDownload;
import firefly.artifact.support.NoTransaction;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * 为一次部署生成下载地址：只允许 GET 这一个对象，短期有效。
 *
 * <p>生成之前做两层核对，两者的处理办法不同：
 *
 * <ul>
 *   <li>请求带来的 SHA-256 和大小与索引不同，说明制品在触发之后被重新上传过
 *       （ARTIFACT_OVERWRITTEN），重新执行流水线即可；
 *   <li>对象不在了，或者与索引对不上（外部改动，或者上传失败留下的不一致），需要重新上传制品
 *       （ARTIFACT_OBJECT_MISSING、ARTIFACT_OBJECT_CHANGED）。
 * </ul>
 *
 * <p>无论哪一种都明确失败，不会改为交出别的内容。预签名地址只出现在返回值里，不保存，也不写日志。
 */
@Slf4j
@Service
public class ArtifactDownloadService {

    private final ArtifactRepositoryService repositoryService;
    private final ArtifactQueryService queryService;
    private final ArtifactStorage storage;
    private final Clock clock;
    private final Duration presignTtl;

    public ArtifactDownloadService(
        ArtifactRepositoryService repositoryService,
        ArtifactQueryService queryService,
        ArtifactStorage storage,
        Clock clock,
        ArtifactProperties properties) {
        this.repositoryService = repositoryService;
        this.queryService = queryService;
        this.storage = storage;
        this.clock = clock;
        this.presignTtl = properties.getDownload().getPresignTtl();
    }

    /**
     * @param sha256 流水线服务在触发时记下的 SHA-256
     * @param sizeBytes 流水线服务在触发时记下的大小
     */
    public DownloadUrlResponse createDownloadUrl(
        String repositoryId, String artifactName, String sha256, long sizeBytes) {
        // 1. 读取索引（短读取）。
        ArtifactRepositoryEntity repository = repositoryService.requireActive(repositoryId);
        ArtifactEntity artifact = queryService.requireArtifact(repository, artifactName);

        // 2. 核对内容没有被覆盖。重新上传的内容与原来完全相同时不算被覆盖。
        if (!artifact.getSha256().equals(sha256) || artifact.getSizeBytes() != sizeBytes) {
            throw new ArtifactException(
                HttpStatus.CONFLICT,
                ArtifactErrorCodes.OVERWRITTEN,
                "Artifact "
                    + artifactName
                    + " was uploaded again after it was selected; run the pipeline again");
        }

        // 3. 核对对象（无事务）。
        NoTransaction.require("Checking the artifact object");
        String bucket = repository.getBucketName();
        String key = ArtifactNaming.objectKey(repository.getRepositoryName(), artifactName);
        String versionId = artifact.getObjectVersionId();
        try {
            ObjectMetadata object =
                storage
                    .headObject(bucket, key, versionId)
                    .orElseThrow(
                        () ->
                            new ArtifactException(
                                HttpStatus.CONFLICT,
                                ArtifactErrorCodes.OBJECT_MISSING,
                                "The stored object of artifact "
                                    + artifactName
                                    + " no longer exists; upload the artifact again"));
            if (object.sizeBytes() != artifact.getSizeBytes()
                || !sameEtag(object.etag(), artifact.getObjectEtag())) {
                throw new ArtifactException(
                    HttpStatus.CONFLICT,
                    ArtifactErrorCodes.OBJECT_CHANGED,
                    "The stored object of artifact "
                        + artifactName
                        + " no longer matches the index; upload the artifact again");
            }

            // 4. 生成预签名 GET。有 VersionId 时绑定它；没有时要求下载请求带上 If-Match，
            //    这样"核对之后、下载之前对象又被改写"的情况在下载时就失败。
            //    过期时间按签名之前的时刻算，所以报给调用方的不会晚于地址真正的过期时间。
            Instant expiresAt = clock.instant().plus(presignTtl).truncatedTo(ChronoUnit.SECONDS);
            PresignedDownload download =
                StringUtils.hasText(versionId)
                    ? storage.presignGet(bucket, key, versionId, null, presignTtl)
                    : storage.presignGet(
                        bucket, key, null, quoted(artifact.getObjectEtag()), presignTtl);
            return new DownloadUrlResponse(download.url(), expiresAt, download.headers());
        } catch (ArtifactStorageException exception) {
            log.warn(
                "Failed to prepare download: repository={}, artifact={}",
                repository.getRepositoryName(),
                artifactName,
                exception);
            throw new ArtifactException(
                HttpStatus.BAD_GATEWAY,
                ArtifactErrorCodes.STORAGE_FAILED,
                "Failed to prepare the download: " + exception.getMessage(),
                exception);
        }
    }

    /** ETag 有的地方带引号，有的地方不带，比较时不看引号。 */
    private static boolean sameEtag(String left, String right) {
        return unquoted(left).equals(unquoted(right));
    }

    private static String unquoted(String etag) {
        if (etag == null) {
            return "";
        }
        String value = etag.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /** If-Match 请求头里的 ETag 要带引号。 */
    private static String quoted(String etag) {
        return "\"" + unquoted(etag) + "\"";
    }
}
