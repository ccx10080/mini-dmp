package com.minidmp.api;

import com.minidmp.common.SqlIdentifierValidator;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 全局统一异常处理器：
 * 统一输出 { code, message, trace_id, data } 契约，拦截敏感凭据泄漏，并映射准确的 HTTP 状态码。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .filter(m -> m != null && !m.isBlank())
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST",
                detail.isBlank() ? "请求参数校验失败" : detail);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Map<String, Object>> handleConstraintViolation(ConstraintViolationException ex) {
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST", ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(IllegalArgumentException ex) {
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST", ex.getMessage());
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Map<String, Object>> handleForbidden(SecurityException ex) {
        return build(HttpStatus.FORBIDDEN, "FORBIDDEN", ex.getMessage());
    }

    @ExceptionHandler({EmptyResultDataAccessException.class, NoSuchElementException.class})
    public ResponseEntity<Map<String, Object>> handleNotFound(RuntimeException ex) {
        return build(HttpStatus.NOT_FOUND, "NOT_FOUND", "请求的资源不存在或已被删除");
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) status = HttpStatus.BAD_REQUEST;
        return build(status, status.name(), ex.getReason());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception ex) {
        String traceId = "err_" + UUID.randomUUID().toString().substring(0, 8);
        String safeMsg = SqlIdentifierValidator.redactCredentials(
                ex.getMessage() == null ? "服务器内部异常" : ex.getMessage());
        log.error("[{}] Unhandled API exception: {}", traceId, safeMsg, ex);
        return buildWithTrace(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", safeMsg, traceId);
    }

    private ResponseEntity<Map<String, Object>> build(HttpStatus status, String code, String message) {
        String traceId = "err_" + UUID.randomUUID().toString().substring(0, 8);
        String safeMsg = SqlIdentifierValidator.redactCredentials(message == null ? status.getReasonPhrase() : message);
        return buildWithTrace(status, code, safeMsg, traceId);
    }

    private ResponseEntity<Map<String, Object>> buildWithTrace(HttpStatus status, String code, String safeMsg, String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", safeMsg);
        body.put("trace_id", traceId);
        body.put("data", null);
        return ResponseEntity.status(status).body(body);
    }
}
