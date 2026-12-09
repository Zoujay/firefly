package firefly.artifact.controller;

import firefly.artifact.dto.ArtifactErrorResponse;
import firefly.artifact.exception.ArtifactException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/**
 * 把 {@link ArtifactException} 变成统一的错误响应：code、message、timestamp。
 *
 * <p>制品库服务返回的错误也走这里，状态码、错误码和消息都与它返回的相同。
 */
@RestControllerAdvice
public class ArtifactExceptionHandler {

    @ExceptionHandler(ArtifactException.class)
    public ResponseEntity<ArtifactErrorResponse> handle(ArtifactException exception) {
        return ResponseEntity.status(exception.getStatus())
            .body(
                new ArtifactErrorResponse(
                    exception.getCode(), exception.getMessage(), Instant.now()));
    }
}
