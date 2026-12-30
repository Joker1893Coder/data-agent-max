package com.alibaba.cloud.ai.dataagent.max.auth;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.MDC;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(boolean success, T data, ErrorBody error) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, null);
    }

    public static ApiResponse<Void> error(String code, String message) {
        String traceId = MDC.get("traceId");
        return new ApiResponse<>(false, null,
                new ErrorBody(code, message, traceId == null ? UUID.randomUUID().toString() : traceId));
    }

    public record ErrorBody(String code, String message, String traceId) {
    }

}
