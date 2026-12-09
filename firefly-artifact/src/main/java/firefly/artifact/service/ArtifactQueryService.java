package firefly.artifact.service;

import firefly.artifact.dao.ArtifactDao;
import firefly.artifact.dto.ArtifactResponse;
import firefly.artifact.dto.PageResponse;
import firefly.artifact.dto.RepositoryRef;
import firefly.artifact.dto.SelectableArtifactsResponse;
import firefly.artifact.dto.SelectedArtifactResponse;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 制品的查询。结果直接来自索引，只包含已经上传成功的制品；不访问 TOS，也不扫描 Bucket。
 *
 * <p>"可选范围"是流水线执行时能选的制品：制品库下（给了上传名时只算这个上传名）按上传时间倒序的
 * 前 limit 个。范围在收到请求时现算，不单独保存；limit 和上传名由流水线服务每次带上。
 */
@Service
public class ArtifactQueryService {

    private final ArtifactRepositoryService repositoryService;
    private final ArtifactDao artifactDao;

    public ArtifactQueryService(
        ArtifactRepositoryService repositoryService, ArtifactDao artifactDao) {
        this.repositoryService = repositoryService;
        this.artifactDao = artifactDao;
    }

    /** 制品库下的全部制品，按上传时间倒序分页；可以按上传名过滤。 */
    public PageResponse<ArtifactResponse> list(
        String repositoryId, String uploadName, int page, int size) {
        ArtifactRepositoryEntity repository = repositoryService.requireActive(repositoryId);
        Scope scope = Scope.of(repository, uploadName);
        if (scope.matchesNothing()) {
            return new PageResponse<>(List.of(), page, size, 0);
        }
        long total =
            scope.filtered()
                ? artifactDao.countByRepositoryIdAndUploadName(
                    repository.getId(), scope.uploadName())
                : artifactDao.countByRepositoryId(repository.getId());
        long offset = (long) (page - 1) * size;
        List<ArtifactEntity> artifacts =
            offset >= total ? List.of() : findRecent(scope, (int) offset, size);
        return new PageResponse<>(
            artifacts.stream().map(ArtifactResponse::from).toList(), page, size, total);
    }

    public ArtifactResponse get(String repositoryId, String artifactName) {
        ArtifactRepositoryEntity repository = repositoryService.requireActive(repositoryId);
        return ArtifactResponse.from(requireArtifact(repository, artifactName));
    }

    /** 可选范围内的制品，按上传时间倒序；分页在范围之内进行。 */
    public SelectableArtifactsResponse listSelectable(
        String repositoryId, int limit, String uploadName, int page, int size) {
        ArtifactRepositoryEntity repository = repositoryService.requireActive(repositoryId);
        RepositoryRef repositoryRef = RepositoryRef.from(repository);
        Scope scope = Scope.of(repository, uploadName);
        if (scope.matchesNothing()) {
            return new SelectableArtifactsResponse(repositoryRef, limit, List.of(), page, size, 0);
        }
        long total =
            scope.filtered()
                ? artifactDao.countUpToByUploadName(
                    repository.getId(), scope.uploadName(), limit)
                : artifactDao.countUpTo(repository.getId(), limit);
        long offset = (long) (page - 1) * size;
        List<ArtifactEntity> artifacts =
            offset >= total
                ? List.of()
                // 这一页不能越过范围的末尾。
                : findRecent(scope, (int) offset, (int) Math.min(size, total - offset));
        return new SelectableArtifactsResponse(
            repositoryRef,
            limit,
            artifacts.stream().map(ArtifactResponse::from).toList(),
            page,
            size,
            total);
    }

    /**
     * 核对一个制品此刻能不能被选中，能的话返回它此刻的信息。
     *
     * <p>按顺序核对：制品库存在且可用；制品存在；给了上传名时，制品的上传名与它相同；制品在可选
     * 范围内。别的制品库里即使有同名的制品，也不会被选中。
     */
    public SelectedArtifactResponse getSelectable(
        String repositoryId, String artifactName, int limit, String uploadName) {
        ArtifactRepositoryEntity repository = repositoryService.requireActive(repositoryId);
        ArtifactEntity artifact = requireArtifact(repository, artifactName);

        boolean filtered = StringUtils.hasText(uploadName);
        if (filtered && !artifact.getUploadName().equals(uploadName)) {
            throw new ArtifactException(
                HttpStatus.BAD_REQUEST,
                ArtifactErrorCodes.SELECTION_NOT_ALLOWED,
                "Artifact " + artifactName + " does not belong to the required upload name");
        }

        // 不必把范围内的制品都读出来：只要数一下比它更新的制品有没有达到 limit 个。
        long newer =
            filtered
                ? artifactDao.countNewerByUploadName(
                    repository.getId(),
                    uploadName,
                    artifact.getUploadedAt(),
                    artifact.getId(),
                    limit)
                : artifactDao.countNewer(
                    repository.getId(), artifact.getUploadedAt(), artifact.getId(), limit);
        if (newer >= limit) {
            throw new ArtifactException(
                HttpStatus.BAD_REQUEST,
                ArtifactErrorCodes.SELECTION_OUT_OF_RANGE,
                "Artifact "
                    + artifactName
                    + " is not among the most recent "
                    + limit
                    + " artifacts that can be selected");
        }
        return SelectedArtifactResponse.from(repository, artifact);
    }

    /** 按制品名读取制品库里的一个制品；不存在时返回 404。 */
    ArtifactEntity requireArtifact(ArtifactRepositoryEntity repository, String artifactName) {
        // 不符合制品名规则的名称不可能存在，而且不能拿去和 ASCII 排序规则的列比较。
        if (!ArtifactNaming.isValidArtifactName(artifactName)) {
            throw artifactNotFound();
        }
        return artifactDao
            .findByRepositoryIdAndArtifactName(repository.getId(), artifactName)
            .orElseThrow(ArtifactQueryService::artifactNotFound);
    }

    private List<ArtifactEntity> findRecent(Scope scope, int offset, int limit) {
        return scope.filtered()
            ? artifactDao.findRecentByUploadName(
                scope.repositoryId(), scope.uploadName(), offset, limit)
            : artifactDao.findRecent(scope.repositoryId(), offset, limit);
    }

    private static ArtifactException artifactNotFound() {
        return new ArtifactException(
            HttpStatus.NOT_FOUND, ArtifactErrorCodes.NOT_FOUND, "Artifact was not found");
    }

    /**
     * 一次列表查询的范围：整个制品库，或者其中一个上传名。
     *
     * @param uploadName 不过滤时为 null
     * @param matchesNothing 给出的上传名不符合上传名规则，不可能有制品与它匹配。这样的值不能
     *     拿去和 ASCII 排序规则的列比较，所以不查询，直接当作没有结果
     */
    private record Scope(Long repositoryId, String uploadName, boolean matchesNothing) {

        static Scope of(ArtifactRepositoryEntity repository, String uploadName) {
            if (!StringUtils.hasText(uploadName)) {
                return new Scope(repository.getId(), null, false);
            }
            return new Scope(
                repository.getId(), uploadName, !ArtifactNaming.isValidUploadName(uploadName));
        }

        boolean filtered() {
            return uploadName != null;
        }
    }
}
