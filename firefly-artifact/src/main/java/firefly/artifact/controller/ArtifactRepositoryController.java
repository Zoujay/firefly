package firefly.artifact.controller;

import firefly.artifact.dto.ArtifactErrorResponse;
import firefly.artifact.dto.CreateRepositoryRequest;
import firefly.artifact.dto.PageResponse;
import firefly.artifact.dto.RepositoryResponse;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.service.ArtifactRepositoryService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/** 制品库的新建、查询和删除。名称、类型、Bucket 新建后不可变，所以没有修改接口。 */
@RestController
@RequestMapping("/api/artifacts/repositories")
public class ArtifactRepositoryController {

    private final ArtifactRepositoryService repositoryService;

    public ArtifactRepositoryController(ArtifactRepositoryService repositoryService) {
        this.repositoryService = repositoryService;
    }

    @PostMapping
    public ResponseEntity<RepositoryResponse> create(
        @RequestBody(required = false) CreateRepositoryRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(repositoryService.create(request));
    }

    @GetMapping
    public PageResponse<RepositoryResponse> list(
        @RequestParam(defaultValue = PageParams.DEFAULT_PAGE) @Min(1) int page,
        @RequestParam(defaultValue = PageParams.DEFAULT_SIZE) @Min(1) @Max(PageParams.MAX_SIZE)
        int size) {
        return repositoryService.list(page, size);
    }

    @GetMapping("/{repositoryId}")
    public RepositoryResponse get(@PathVariable String repositoryId) {
        return repositoryService.get(repositoryId);
    }

    @DeleteMapping("/{repositoryId}")
    public ResponseEntity<Void> delete(@PathVariable String repositoryId) {
        repositoryService.delete(repositoryId);
        return ResponseEntity.noContent().build();
    }

    /** 新建请求的请求体不是合法的 JSON 时，和字段不合法一样返回 ARTIFACT_REPOSITORY_INVALID。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ArtifactErrorResponse> handleUnreadableBody(
        HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest()
            .body(
                new ArtifactErrorResponse(
                    ArtifactErrorCodes.REPOSITORY_INVALID,
                    "request body is not valid JSON",
                    Instant.now()));
    }
}
