package firefly.volcano.controller;

import firefly.volcano.dto.VolcanoErrorResponse;
import firefly.volcano.exception.VolcanoException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/** 把 {@link VolcanoException} 变成统一的错误响应：code、message、timestamp。 */
@RestControllerAdvice
public class VolcanoExceptionHandler {

    @ExceptionHandler(VolcanoException.class)
    public ResponseEntity<VolcanoErrorResponse> handle(VolcanoException exception) {
        return ResponseEntity.status(exception.getStatus())
            .body(
                new VolcanoErrorResponse(
                    exception.getCode(), exception.getMessage(), Instant.now()));
    }
}
