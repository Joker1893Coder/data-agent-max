/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class SemanticController {

    private final JdbcTemplate jdbc;

    public SemanticController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/metrics")
    public ApiResponse<List<Map<String, Object>>> metrics() {
        AuthContext.current();
        return ApiResponse.ok(jdbc.queryForList(metricSelect() + " ORDER BY id"));
    }

    @PostMapping("/metrics")
    public ApiResponse<Map<String, Object>> createMetric(@Valid @RequestBody MetricRequest request) {
        AuthContext.requireAnalyst();
        jdbc.update("INSERT INTO semantic_metric(code,name,description,expression,dimensions,unit,owner,enabled) "
                + "VALUES(?,?,?,?,?,?,?,?)", request.code(), request.name(), request.description(), request.expression(),
                request.dimensions(), request.unit(), request.owner(), request.enabled());
        return ApiResponse.ok(jdbc.queryForMap(metricSelect() + " WHERE code=?", request.code()));
    }

    @PutMapping("/metrics/{id}")
    public ApiResponse<Map<String, Object>> updateMetric(@PathVariable long id,
            @Valid @RequestBody MetricRequest request) {
        AuthContext.requireAnalyst();
        if (jdbc.update("UPDATE semantic_metric SET code=?,name=?,description=?,expression=?,dimensions=?,unit=?,"
                + "owner=?,enabled=? WHERE id=?", request.code(), request.name(), request.description(),
                request.expression(), request.dimensions(), request.unit(), request.owner(), request.enabled(), id) == 0) {
            throw ApiException.notFound("指标不存在");
        }
        return ApiResponse.ok(jdbc.queryForMap(metricSelect() + " WHERE id=?", id));
    }

    @DeleteMapping("/metrics/{id}")
    public ApiResponse<Map<String, Boolean>> deleteMetric(@PathVariable long id) {
        AuthContext.requireAdmin();
        if (jdbc.update("DELETE FROM semantic_metric WHERE id=?", id) == 0) {
            throw ApiException.notFound("指标不存在");
        }
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/knowledge")
    public ApiResponse<List<Map<String, Object>>> knowledge(@RequestParam(defaultValue = "") String q) {
        AuthContext.current();
        String query = q.trim();
        if (query.length() > 100) {
            throw ApiException.badRequest("搜索词最多 100 字符");
        }
        if (query.isEmpty()) {
            return ApiResponse.ok(jdbc.queryForList(knowledgeSelect() + " ORDER BY id DESC LIMIT 100"));
        }
        String like = "%" + query.toLowerCase() + "%";
        return ApiResponse.ok(jdbc.queryForList(knowledgeSelect() + " WHERE LOWER(title) LIKE ? "
                + "OR LOWER(content) LIKE ? OR LOWER(tags) LIKE ? "
                + "ORDER BY CASE WHEN LOWER(title) LIKE ? THEN 0 ELSE 1 END,id DESC LIMIT 100", like, like, like, like));
    }

    @PostMapping("/knowledge")
    public ApiResponse<Map<String, Object>> createKnowledge(@Valid @RequestBody KnowledgeRequest request) {
        AuthContext.requireAnalyst();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO knowledge_document(title,category,content,tags) "
                    + "VALUES(?,?,?,?)", new String[] { "id" });
            ps.setString(1, request.title());
            ps.setString(2, request.category());
            ps.setString(3, request.content());
            ps.setString(4, request.tags());
            return ps;
        }, keys);
        return ApiResponse.ok(jdbc.queryForMap(knowledgeSelect() + " WHERE id=?", keys.getKey().longValue()));
    }

    @DeleteMapping("/knowledge/{id}")
    public ApiResponse<Map<String, Boolean>> deleteKnowledge(@PathVariable long id) {
        AuthContext.requireAdmin();
        if (jdbc.update("DELETE FROM knowledge_document WHERE id=?", id) == 0) {
            throw ApiException.notFound("知识文档不存在");
        }
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/lineage")
    public ApiResponse<Map<String, Object>> lineage() {
        AuthContext.current();
        List<String> tables = List.of("customer", "sales_order", "order_item", "product", "marketing_campaign",
                "daily_metric", "semantic_metric");
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (String table : tables) {
            List<String> columns = jdbc.execute((ConnectionCallback<List<String>>) connection -> {
                List<String> result = new ArrayList<>();
                try (var rs = connection.getMetaData().getColumns(null, null, table, null)) {
                    while (rs.next()) {
                        result.add(rs.getString("COLUMN_NAME") + " · " + rs.getString("TYPE_NAME"));
                    }
                }
                return result;
            });
            nodes.add(Map.of("id", table, "name", table, "type", table.equals("semantic_metric") ? "METRIC" : "TABLE",
                    "columns", columns));
        }
        List<Map<String, String>> edges = List.of(edge("customer", "sales_order", "1:N · customer_id"),
                edge("sales_order", "order_item", "1:N · order_id"), edge("product", "order_item", "1:N · product_id"),
                edge("sales_order", "semantic_metric", "指标来源 · revenue/orders"),
                edge("daily_metric", "semantic_metric", "指标目标 · metric_code"),
                edge("marketing_campaign", "daily_metric", "营销归因 · channel"));
        return ApiResponse.ok(Map.of("nodes", nodes, "edges", edges));
    }

    private Map<String, String> edge(String source, String target, String relation) {
        Map<String, String> edge = new LinkedHashMap<>();
        edge.put("source", source);
        edge.put("target", target);
        edge.put("relation", relation);
        return edge;
    }

    private String metricSelect() {
        return "SELECT id,code,name,description,expression,dimensions,unit,owner,enabled,created_at AS \"createdAt\" "
                + "FROM semantic_metric";
    }

    private String knowledgeSelect() {
        return "SELECT id,title,category,content,tags,created_at AS \"createdAt\" FROM knowledge_document";
    }

    public record MetricRequest(@NotBlank @Size(max = 80) String code, @NotBlank @Size(max = 100) String name,
            @Size(max = 1000) String description, @NotBlank @Size(max = 1000) String expression,
            @Size(max = 1000) String dimensions, @Size(max = 30) String unit, @Size(max = 100) String owner,
            Boolean enabled) {
        public MetricRequest {
            if (enabled == null) {
                enabled = true;
            }
        }
    }

    public record KnowledgeRequest(@NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 80) String category,
            @NotBlank @Size(max = 200000) String content, @Size(max = 500) String tags) {
    }
}
