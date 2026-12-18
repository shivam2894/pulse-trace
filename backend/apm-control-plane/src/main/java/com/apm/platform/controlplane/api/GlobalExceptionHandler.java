package com.apm.platform.controlplane.api;

import com.apm.platform.shared.api.ApiErrorResponse;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ForbiddenScopeException;
import com.apm.platform.shared.exception.QueryOverloadException;
import com.apm.platform.shared.exception.QueryTimeoutException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        List<ApiErrorResponse.FieldErrorDetail> fields = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> new ApiErrorResponse.FieldErrorDetail(fe.getField(), fe.getDefaultMessage()))
                .toList();
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed", req.getRequestURI(), fields);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArg(IllegalArgumentException ex, HttpServletRequest req) {
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST", ex.getMessage(), req.getRequestURI(), List.of());
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNotFound(ResourceNotFoundException ex, HttpServletRequest req) {
        return build(HttpStatus.NOT_FOUND, ex.getCode(), ex.getMessage(), req.getRequestURI(), List.of());
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleConflict(ConflictException ex, HttpServletRequest req) {
        return build(HttpStatus.CONFLICT, ex.getCode(), ex.getMessage(), req.getRequestURI(), List.of());
    }

    @ExceptionHandler(ForbiddenScopeException.class)
    public ResponseEntity<ApiErrorResponse> handleForbidden(ForbiddenScopeException ex, HttpServletRequest req) {
        return build(HttpStatus.FORBIDDEN, ex.getCode(), ex.getMessage(), req.getRequestURI(), List.of());
    }

    @ExceptionHandler(QueryOverloadException.class)
    public ResponseEntity<ApiErrorResponse> handleQueryOverload(QueryOverloadException ex, HttpServletRequest req) {
        HttpStatus status = HttpStatus.resolve(ex.getStatus());
        if (status == null) {
            status = HttpStatus.SERVICE_UNAVAILABLE;
        }
        return build(status, ex.getCode(), ex.getMessage(), req.getRequestURI(), List.of());
    }

    @ExceptionHandler(QueryTimeoutException.class)
    public ResponseEntity<ApiErrorResponse> handleQueryTimeout(QueryTimeoutException ex, HttpServletRequest req) {
        return build(HttpStatus.GATEWAY_TIMEOUT, ex.getCode(), ex.getMessage(), req.getRequestURI(), List.of());
    }

    private ResponseEntity<ApiErrorResponse> build(
            HttpStatus status, String code, String message, String path, List<ApiErrorResponse.FieldErrorDetail> fields) {
        ApiErrorResponse body = new ApiErrorResponse(
                Instant.now(),
                status.value(),
                status.getReasonPhrase(),
                code,
                message,
                path,
                fields
        );
        return ResponseEntity.status(status).body(body);
    }
}
