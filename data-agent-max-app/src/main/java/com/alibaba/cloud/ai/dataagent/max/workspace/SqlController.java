/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.PreparedStatement;
import java.sql.Statement;

@RestController
@RequestMapping("/api/sql")
public class SqlController {

    private final QueryExecutionService queries;
    private final JdbcTemplate jdbc;

    public SqlController(QueryExecutionService queries, JdbcTemplate jdbc) {
        this.queries = queries;
        this.jdbc = jdbc;
    }

    @PostMapping("/execute")
    public ApiResponse<QueryExecutionService.QueryResult> execute(@Valid @RequestBody ExecuteRequest request) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        int limit = request.limit() == null ? QueryGuard.MAX_ROWS : request.limit();
        return ApiResponse.ok(queries.execute(request.sql(), user, "SQL 工作台", "MANUAL", limit));
    }

    @PostMapping("/explain")
    public ApiResponse<Map<String, Object>> explain(@Valid @RequestBody ExplainRequest request) {
        AuthContext.requireAnalyst();
        QueryGuard.Inspection inspection = queries.explain(request.sql());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("safe", true);
        result.put("normalizedSql", inspection.normalizedSql());
        result.put("tables", inspection.tables());
        result.put("risks", inspection.risks());
        result.put("estimatedRows", -1);
        result.put("plan", "静态策略检查通过；数据库在执行时应用只读连接、8 秒超时和 1000 行上限。");
        return ApiResponse.ok(result);
    }

    @GetMapping("/snippets")
    public ApiResponse<List<Map<String, Object>>> snippets() {
        CurrentUser user = AuthContext.current();
        return ApiResponse.ok(jdbc.queryForList("SELECT id,user_id AS \"userId\",name,sql_text AS sql,"
                + "description,is_shared AS shared,created_at AS \"createdAt\" FROM saved_query "
                + "WHERE user_id=? OR is_shared=TRUE ORDER BY id DESC", user.id()));
    }

    @PostMapping("/snippets")
    public ApiResponse<Map<String, Object>> save(@Valid @RequestBody SnippetRequest request) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        queries.explain(request.sql());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO saved_query(user_id,name,sql_text,"
                    + "description,is_shared) VALUES(?,?,?,?,?)", new String[] { "id" });
            ps.setLong(1, user.id());
            ps.setString(2, request.name());
            ps.setString(3, request.sql());
            ps.setString(4, request.description());
            ps.setBoolean(5, request.shared());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        return ApiResponse.ok(jdbc.queryForMap("SELECT id,user_id AS \"userId\",name,sql_text AS sql,"
                + "description,is_shared AS shared,created_at AS \"createdAt\" FROM saved_query WHERE id=?", id));
    }

    @DeleteMapping("/snippets/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        int changed = user.role().equals("ADMIN") ? jdbc.update("DELETE FROM saved_query WHERE id=?", id)
                : jdbc.update("DELETE FROM saved_query WHERE id=? AND user_id=?", id, user.id());
        if (changed == 0) {
            throw ApiException.notFound("SQL 片段不存在或无权删除");
        }
        return ApiResponse.ok(Map.of("deleted", true));
    }

    public record ExecuteRequest(@NotBlank @Size(max = 20000) String sql, @Min(1) @Max(1000) Integer limit) {
    }

    public record ExplainRequest(@NotBlank @Size(max = 20000) String sql) {
    }

    public record SnippetRequest(@NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 20000) String sql,
            @Size(max = 1000) String description, Boolean shared) {
        public SnippetRequest {
            if (shared == null) {
                shared = false;
            }
        }
    }
}
