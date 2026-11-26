package com.linkprobe.api;

import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 统一参数、业务和基础设施错误；详细堆栈只写日志，不暴露到接口响应。 */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    public record ErrorBody(String code, String message, List<String> details, Instant timestamp) {}

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorBody> handleApi(ApiException ex) {
        var headers = new HttpHeaders();
        // Retry-After 使用 HTTP 约定的秒数，不是毫秒。
        if (ex.retryAfter() != null) headers.set(HttpHeaders.RETRY_AFTER, ex.retryAfter().toString());
        return new ResponseEntity<>(body(ex.code(), ex.getMessage(), List.of()), headers, ex.status());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorBody> handleValidation(MethodArgumentNotValidException ex) {
        // 返回字段路径，便于定位批量输入中具体哪一行、哪个参数不合法。
        var details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage()).toList();
        return ResponseEntity.badRequest().body(body("VALIDATION_ERROR", "Invalid request", details));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorBody> handleBadRequest(Exception ex) {
        return ResponseEntity.badRequest().body(body("BAD_REQUEST", "Malformed JSON, field type or task ID", List.of()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorBody> handleNotFound(NoResourceFoundException ex) {
        return ResponseEntity.status(404).body(body("NOT_FOUND", "Resource not found", List.of()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorBody> handleMethod(HttpRequestMethodNotSupportedException ex) {
        var headers = new HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) headers.setAllow(ex.getSupportedHttpMethods());
        return new ResponseEntity<>(body("METHOD_NOT_ALLOWED", "HTTP method not supported", List.of()), headers, HttpStatus.METHOD_NOT_ALLOWED);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorBody> handleMediaType(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(415).body(body("UNSUPPORTED_MEDIA_TYPE", "Use application/json", List.of()));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ErrorBody> handleDatabase(DataAccessException ex) {
        // 存储不可用是可恢复故障，返回 503；探测目标自身连接失败仍通过任务结果表达。
        log.error("Database operation failed", ex);
        return ResponseEntity.status(503).header(HttpHeaders.RETRY_AFTER, "3")
                .body(body("STORAGE_UNAVAILABLE", "Storage temporarily unavailable", List.of()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> handleUnexpected(Exception ex) {
        log.error("Unexpected request failure", ex);
        return ResponseEntity.internalServerError().body(body("INTERNAL_ERROR", "Internal server error", List.of()));
    }

    private ErrorBody body(String code, String message, List<String> details) {
        return new ErrorBody(code, message, details, Instant.now());
    }
}
