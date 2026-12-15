package firefly.artifact.controller;

import firefly.artifact.dto.UploadResponse;
import firefly.artifact.service.ArtifactUploadService;
import firefly.artifact.service.UploadRequest;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 上传制品。请求体是文件的原始字节，不使用 multipart：
 *
 * <pre>
 * curl --fail -T target/order-service.jar \
 *   "http://localhost:9998/api/artifacts/repositories/{repositoryId}/uploads/1.8.2/"
 * </pre>
 *
 * <p>这里有意不用 {@code @RequestBody}，而是把请求交给服务层，需要时才打开输入流：被拒绝的
 * 上传（同名的正式版本、超过大小上限等）因此不会读取请求体。
 */
@RestController
public class ArtifactUploadController {

    static final String SHA256_HEADER = "X-Firefly-Sha256";

    private final ArtifactUploadService uploadService;

    public ArtifactUploadController(ArtifactUploadService uploadService) {
        this.uploadService = uploadService;
    }

    /** 新建制品返回 201，覆盖已有的 SNAPSHOT 返回 200，响应体相同。 */
    @PutMapping("/api/artifacts/repositories/{repositoryId}/uploads/{version}/{fileName}")
    public ResponseEntity<UploadResponse> upload(
        @PathVariable String repositoryId,
        @PathVariable String version,
        @PathVariable String fileName,
        @RequestHeader(value = SHA256_HEADER, required = false) String sha256,
        HttpServletRequest request) {
        UploadResponse response =
            uploadService.upload(
                new UploadRequest(
                    repositoryId,
                    version,
                    fileName,
                    contentLength(request),
                    sha256,
                    request::getInputStream));
        return ResponseEntity.status(response.overwritten() ? HttpStatus.OK : HttpStatus.CREATED)
            .body(response);
    }

    /** Content-Length 请求头的值；没有带，或者不是一个数字时返回 null。 */
    private static Long contentLength(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.CONTENT_LENGTH);
        if (header == null) {
            return null;
        }
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException exception) {
            return null;
        }
    }
}
