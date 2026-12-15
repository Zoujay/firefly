package firefly.artifact.service;

import firefly.artifact.dao.ArtifactDao;
import firefly.artifact.dao.ArtifactRepositoryDao;
import firefly.artifact.dto.CreateRepositoryRequest;
import firefly.artifact.dto.PageResponse;
import firefly.artifact.dto.RepositoryResponse;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.model.ArtifactRepositoryType;
import firefly.artifact.storage.ArtifactStorage;
import firefly.artifact.storage.ArtifactStorageException;
import firefly.artifact.storage.BucketCheckResult;
import firefly.artifact.support.NoTransaction;
import firefly.artifact.support.UtcTime;

import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 制品库的新建、查询和删除。
 *
 * <p>这个类有意不做成事务性的：新建时要先访问 TOS 核对 Bucket，这一步必须在事务之外。需要事务
 * 的地方只有两处，都很短：插入一行，以及"确认是空库再删除"。
 */
@Slf4j
@Service
public class ArtifactRepositoryService {

    static final int MIN_NAME_LENGTH = 2;
    static final int MAX_NAME_LENGTH = 64;
    static final int MAX_DESCRIPTION_LENGTH = 512;

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]*");

    /** TOS 对 Bucket 名称的要求：3～63 个字符，小写字母、数字和连字符，首尾不能是连字符。 */
    private static final Pattern BUCKET = Pattern.compile("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]");

    private final ArtifactRepositoryDao repositoryDao;
    private final ArtifactDao artifactDao;
    private final ArtifactStorage storage;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public ArtifactRepositoryService(
        ArtifactRepositoryDao repositoryDao,
        ArtifactDao artifactDao,
        ArtifactStorage storage,
        TransactionTemplate transactionTemplate,
        Clock clock) {
        this.repositoryDao = repositoryDao;
        this.artifactDao = artifactDao;
        this.storage = storage;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    /**
     * 新建制品库：校验字段、核对 Bucket（无事务）、写入（短事务）。
     *
     * <p>新建不向 Bucket 写入任何对象，所以写权限不在这时验证。接口不是幂等的：同名的第二次
     * 请求返回 409。
     */
    public RepositoryResponse create(CreateRepositoryRequest request) {
        NewRepository fields = validate(request);
        checkBucket(fields.bucket());
        return RepositoryResponse.from(insert(fields));
    }

    public PageResponse<RepositoryResponse> list(int page, int size) {
        Page<ArtifactRepositoryEntity> result =
            repositoryDao.findAll(
                PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "id")));
        return new PageResponse<>(
            result.getContent().stream().map(RepositoryResponse::from).toList(),
            page,
            size,
            result.getTotalElements());
    }

    public RepositoryResponse get(String publicId) {
        return RepositoryResponse.from(
            repositoryDao
                .findByPublicId(publicId)
                .orElseThrow(ArtifactRepositoryService::notFound));
    }

    /**
     * 删除制品库，只在"没有任何制品"时允许。只移除索引里的记录，不触碰 Bucket。
     *
     * <p>制品库服务不知道有哪些流水线引用了它，删除时不检查这一点。
     */
    public void delete(String publicId) {
        transactionTemplate.executeWithoutResult(
            status -> {
                ArtifactRepositoryEntity repository =
                    repositoryDao
                        .findByPublicIdForUpdate(publicId)
                        .orElseThrow(ArtifactRepositoryService::notFound);
                if (artifactDao.existsByRepositoryId(repository.getId())) {
                    throw new ArtifactException(
                        HttpStatus.CONFLICT,
                        ArtifactErrorCodes.REPOSITORY_NOT_EMPTY,
                        "Artifact repository still has artifacts and cannot be deleted");
                }
                repositoryDao.delete(repository);
            });
    }

    /** 读取一个可用的制品库；不存在或不是 ACTIVE 时返回 404。 */
    public ArtifactRepositoryEntity requireActive(String publicId) {
        return repositoryDao
            .findByPublicId(publicId)
            .filter(ArtifactRepositoryEntity::isActive)
            .orElseThrow(ArtifactRepositoryService::notFound);
    }

    /** 按字段规则校验新建请求，不访问数据库和 TOS。 */
    static NewRepository validate(CreateRepositoryRequest request) {
        if (request == null) {
            throw invalid("request body is required");
        }
        String name = request.name();
        if (name == null
            || name.length() < MIN_NAME_LENGTH
            || name.length() > MAX_NAME_LENGTH
            || !NAME.matcher(name).matches()) {
            throw invalid(
                "name must be 2-64 characters of [a-z0-9-] and start with a letter or digit");
        }
        ArtifactRepositoryType type =
            ArtifactRepositoryType.parse(request.type())
                .orElseThrow(() -> invalid("type must be one of JAVA, GOLANG, PYTHON"));
        String description = request.description() == null ? "" : request.description();
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            throw invalid("description must not be longer than 512 characters");
        }
        String bucket = request.bucket();
        if (bucket == null || !BUCKET.matcher(bucket).matches()) {
            throw invalid(
                "bucket must be the name of an existing TOS bucket: 3-63 characters of"
                    + " [a-z0-9-] that neither start nor end with '-'");
        }
        return new NewRepository(name, type, description, bucket);
    }

    private void checkBucket(String bucket) {
        NoTransaction.require("Checking the bucket");
        BucketCheckResult result;
        try {
            result = storage.checkBucket(bucket);
        } catch (ArtifactStorageException exception) {
            log.warn("Bucket check failed: bucket={}", bucket, exception);
            throw new ArtifactException(
                HttpStatus.BAD_GATEWAY,
                ArtifactErrorCodes.BUCKET_CHECK_FAILED,
                "Failed to check the bucket: " + exception.getMessage(),
                exception);
        }
        switch (result) {
            case NOT_FOUND ->
                throw new ArtifactException(
                    HttpStatus.BAD_REQUEST,
                    ArtifactErrorCodes.BUCKET_NOT_FOUND,
                    "Bucket does not exist: " + bucket);
            case REGION_MISMATCH ->
                throw new ArtifactException(
                    HttpStatus.BAD_REQUEST,
                    ArtifactErrorCodes.BUCKET_REGION_MISMATCH,
                    "Bucket is not in the region configured for the artifact service: " + bucket);
            case OK -> {
                // Bucket 可用。
            }
        }
    }

    private ArtifactRepositoryEntity insert(NewRepository fields) {
        LocalDateTime now = UtcTime.now(clock);
        ArtifactRepositoryEntity repository =
            new ArtifactRepositoryEntity()
                .setPublicId(UUID.randomUUID().toString())
                .setRepositoryName(fields.name())
                .setDescription(fields.description())
                .setRepositoryType(fields.type())
                .setStorageType(ArtifactRepositoryEntity.STORAGE_TYPE_TOS)
                .setBucketName(fields.bucket())
                .setStatus(ArtifactRepositoryEntity.STATUS_ACTIVE)
                .setCreatedBy("")
                .setCreatedAt(now)
                .setUpdatedAt(now);
        try {
            return repositoryDao.saveAndFlush(repository);
        } catch (DataIntegrityViolationException exception) {
            // 名称是否重复以唯一索引为准，这里只是确认撞上的确实是名称。
            if (repositoryDao.existsByRepositoryName(fields.name())) {
                throw new ArtifactException(
                    HttpStatus.CONFLICT,
                    ArtifactErrorCodes.REPOSITORY_NAME_EXISTS,
                    "Artifact repository name already exists: " + fields.name());
            }
            throw exception;
        }
    }

    private static ArtifactException invalid(String message) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST, ArtifactErrorCodes.REPOSITORY_INVALID, message);
    }

    private static ArtifactException notFound() {
        return new ArtifactException(
            HttpStatus.NOT_FOUND,
            ArtifactErrorCodes.REPOSITORY_NOT_FOUND,
            "Artifact repository was not found");
    }

    /** 通过校验的新建请求。 */
    record NewRepository(
        String name, ArtifactRepositoryType type, String description, String bucket) {

    }
}
