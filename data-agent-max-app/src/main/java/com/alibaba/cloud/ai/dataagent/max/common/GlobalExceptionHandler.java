/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.common;

import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse<Void>> api(ApiException ex) {
        return response(ex.status(), ex.code(), ex.getMessage());
    }

    @ExceptionHandler(QueryGuard.SqlPolicyException.class)
    public ResponseEntity<ApiResponse<Void>> sql(QueryGuard.SqlPolicyException ex) {
        return response(HttpStatus.BAD_REQUEST, "SQL_POLICY_VIOLATION", ex.getMessage());
    }

    @ExceptionHandler({ MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class, IllegalArgumentException.class })
    public ResponseEntity<ApiResponse<Void>> badRequest(Exception ex) {
        String message = ex instanceof MethodArgumentNotValidException validation
                && validation.getBindingResult().getFieldError() != null
                        ? validation.getBindingResult().getFieldError().getDefaultMessage()
                        : "请求参数格式不正确";
        return response(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> notFound(NoResourceFoundException ex) {
        return response(HttpStatus.NOT_FOUND, "NOT_FOUND", "请求的资源不存在");
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> status(ResponseStatusException ex) {
        return response(HttpStatus.valueOf(ex.getStatusCode().value()), ex.getStatusCode().toString(),
                ex.getReason() == null ? "请求失败" : ex.getReason());
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> database(DataAccessException ex, HttpServletRequest request) {
        String trace = MDC.get("traceId");
        log.warn("Database request failed traceId={} path={}: {}", trace, request.getRequestURI(), ex.getMessage());
        return response(HttpStatus.BAD_REQUEST, "QUERY_EXECUTION_FAILED", "查询执行失败，请检查字段、权限或联系管理员");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> unknown(Exception ex, HttpServletRequest request) {
        log.error("Unhandled request failure path={}", request.getRequestURI(), ex);
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "服务暂时不可用，请稍后重试");
    }

    private ResponseEntity<ApiResponse<Void>> response(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(ApiResponse.error(code, message, MDC.get("traceId")));
    }
}
