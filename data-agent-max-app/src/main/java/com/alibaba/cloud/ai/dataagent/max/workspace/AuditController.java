/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class AuditController {

    private static final String AUDIT_SELECT = "SELECT a.id,a.trace_id AS \"traceId\",a.user_id AS \"userId\","
            + "u.display_name AS \"displayName\",a.question,a.sql_text AS sql,a.status,a.row_count AS \"rowCount\","
            + "a.duration_ms AS \"durationMs\",a.model_provider AS \"modelProvider\",a.error_message AS \"errorMessage\","
            + "a.created_at AS \"createdAt\"";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AuditController(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/audit")
    public ApiResponse<Object> audit(@RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        AuthContext.requireAdmin();
        StringBuilder from = new StringBuilder(
                " FROM query_audit a LEFT JOIN app_user u ON u.id=a.user_id WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!status.isBlank()) {
            if (!status.matches("SUCCESS|FAILED")) {
                throw ApiException.badRequest("审计状态筛选无效");
            }
            from.append(" AND a.status=?");
            args.add(status);
        }
        if (!q.isBlank()) {
            from.append(" AND (LOWER(a.question) LIKE ? OR LOWER(a.sql_text) LIKE ? OR a.trace_id=?)");
            String like = "%" + q.toLowerCase() + "%";
            args.add(like);
            args.add(like);
            args.add(q);
        }
        if (PageRequest.requested(page, size)) {
            PageRequest request = PageRequest.of(page, size);
            Long counted = jdbc.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray());
            long total = counted == null ? 0 : counted;
            List<Map<String, Object>> items = List.of();
            if (request.offset() < total) {
                List<Object> pageArgs = new ArrayList<>(args);
                pageArgs.add(request.size());
                pageArgs.add(request.offset());
                items = jdbc.queryForList(AUDIT_SELECT + from + " ORDER BY a.id DESC LIMIT ? OFFSET ?",
                        pageArgs.toArray());
            }
            return ApiResponse.ok(PageResponse.of(items, request, total));
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return ApiResponse.ok(jdbc.queryForList(AUDIT_SELECT + from + " ORDER BY a.id DESC LIMIT " + safeLimit,
                args.toArray()));
    }

    @GetMapping("/audit/{traceId}")
    public ApiResponse<Map<String, Object>> trace(@PathVariable String traceId) {
        CurrentUser user = AuthContext.current();
        Map<String, Object> audit = findAudit(traceId, user);
        return ApiResponse.ok(audit);
    }

    @GetMapping("/export/query/{traceId}.csv")
    public ResponseEntity<byte[]> export(@PathVariable String traceId) {
        CurrentUser user = AuthContext.current();
        findAudit(traceId, user);
        List<Map<String, Object>> messages = jdbc.queryForList("SELECT m.result_json,s.user_id FROM chat_message m "
                + "JOIN chat_session s ON s.id=m.session_id WHERE m.trace_id=? ORDER BY m.id DESC", traceId);
        if (messages.isEmpty() || (!user.role().equals("ADMIN")
                && !user.id().equals(((Number) messages.get(0).get("user_id")).longValue()))) {
            throw ApiException.notFound("该追踪记录没有可导出的结果");
        }
        try {
            JsonNode result = objectMapper.readTree((String) messages.get(0).get("result_json"));
            StringBuilder csv = new StringBuilder("﻿");
            appendCsvRow(csv, result.path("columns"));
            for (JsonNode row : result.path("rows")) {
                appendCsvRow(csv, row);
            }
            ContentDisposition disposition = ContentDisposition.attachment().filename("query-" + traceId + ".csv",
                    StandardCharsets.UTF_8).build();
            return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                    .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                    .body(csv.toString().getBytes(StandardCharsets.UTF_8));
        }
        catch (Exception ex) {
            throw ApiException.badRequest("结果格式无法导出，请重新执行查询");
        }
    }

    @PostMapping("/feedback")
    public ApiResponse<Map<String, Boolean>> feedback(@Valid @RequestBody FeedbackRequest request) {
        CurrentUser user = AuthContext.current();
        jdbc.update("INSERT INTO feature_feedback(user_id,feature,rating,comment) VALUES(?,?,?,?)", user.id(),
                request.feature(), request.rating(), request.comment());
        return ApiResponse.ok(Map.of("updated", true));
    }

    private Map<String, Object> findAudit(String traceId, CurrentUser user) {
        if (!traceId.matches("[a-fA-F0-9-]{36}")) {
            throw ApiException.badRequest("Trace ID 格式不正确");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,trace_id AS \"traceId\",user_id AS \"userId\","
                + "question,sql_text AS sql,status,row_count AS \"rowCount\",duration_ms AS \"durationMs\","
                + "model_provider AS \"modelProvider\",error_message AS \"errorMessage\",created_at AS \"createdAt\" "
                + "FROM query_audit WHERE trace_id=?", traceId);
        if (rows.isEmpty()) {
            throw ApiException.notFound("审计记录不存在");
        }
        Long owner = ((Number) rows.get(0).get("userId")).longValue();
        if (!user.role().equals("ADMIN") && !user.id().equals(owner)) {
            throw ApiException.forbidden("无权查看其他用户的审计记录");
        }
        return rows.get(0);
    }

    private void appendCsvRow(StringBuilder csv, JsonNode row) {
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) {
                csv.append(',');
            }
            JsonNode cell = row.get(i);
            String value = cell == null || cell.isNull() ? "" : cell.asText();
            String normalized = value.stripLeading();
            if (!cell.isNumber() && !normalized.isEmpty() && "=+-@\t\r\n".indexOf(normalized.charAt(0)) >= 0) {
                value = "'" + value;
            }
            csv.append('"').append(value.replace("\"", "\"\"")).append('"');
        }
        csv.append("\r\n");
    }

    public record FeedbackRequest(@NotBlank @Size(max = 80) String feature, @Min(1) @Max(5) int rating,
            @Size(max = 1000) String comment) {
    }
}
