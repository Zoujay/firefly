package firefly.query.controller;

import firefly.query.dto.PipelineErrorResponse;
import firefly.query.exception.PipelineQueryException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/** 把 {@link PipelineQueryException} 变成统一的错误响应：code、message、timestamp。 */
@RestControllerAdvice
public class PipelineQueryExceptionHandler {

    @ExceptionHandler(PipelineQueryException.class)
    public ResponseEntity<PipelineErrorResponse> handle(PipelineQueryException exception) {
        return ResponseEntity.status(exception.getStatus())
            .body(
                new PipelineErrorResponse(
                    exception.getCode(), exception.getMessage(), Instant.now()));
    }
}
