/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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

@RestController
@RequestMapping("/api")
public class CollaborationController {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public CollaborationController(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/dashboards")
    public ApiResponse<List<Map<String, Object>>> dashboards() {
        CurrentUser user = AuthContext.current();
        return ApiResponse.ok(jdbc.queryForList(dashboardSelect()
                + " WHERE d.user_id=? OR d.is_shared=TRUE OR ?='ADMIN' ORDER BY d.id DESC LIMIT 200", user.id(),
                user.role()));
    }

    @PostMapping("/dashboards")
    public ApiResponse<Map<String, Object>> createDashboard(@Valid @RequestBody DashboardRequest request) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        try {
            objectMapper.readTree(request.layoutJson());
        }
        catch (Exception ex) {
            throw ApiException.badRequest("看板布局必须是有效 JSON");
        }
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO dashboard_config(user_id,name,layout_json,"
                    + "is_shared) VALUES(?,?,?,?)", new String[] { "id" });
            ps.setLong(1, user.id());
            ps.setString(2, request.name());
            ps.setString(3, request.layoutJson());
            ps.setBoolean(4, request.shared());
            return ps;
        }, keys);
        return ApiResponse.ok(jdbc.queryForMap(dashboardSelect() + " WHERE d.id=?", keys.getKey().longValue()));
    }

    @DeleteMapping("/dashboards/{id}")
    public ApiResponse<Map<String, Boolean>> deleteDashboard(@PathVariable long id) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        int changed = user.role().equals("ADMIN") ? jdbc.update("DELETE FROM dashboard_config WHERE id=?", id)
                : jdbc.update("DELETE FROM dashboard_config WHERE id=? AND user_id=?", id, user.id());
        if (changed == 0) {
            throw ApiException.notFound("看板不存在或无权删除");
        }
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/alerts")
    public ApiResponse<Map<String, Object>> alerts() {
        AuthContext.current();
        List<Map<String, Object>> rules = jdbc.queryForList("SELECT id,name,metric_code AS \"metricCode\",operator,"
                + "threshold_value AS \"thresholdValue\",channel,enabled,created_by AS \"createdBy\","
                + "created_at AS \"createdAt\" FROM alert_rule ORDER BY id DESC LIMIT 200");
        List<Map<String, Object>> events = jdbc.queryForList("SELECT e.id,e.rule_id AS \"ruleId\",r.name AS \"ruleName\","
                + "r.metric_code AS \"metricCode\",e.actual_value AS \"actualValue\",e.status,e.created_at AS \"createdAt\" "
                + "FROM alert_event e JOIN alert_rule r ON r.id=e.rule_id ORDER BY e.id DESC LIMIT 200");
        return ApiResponse.ok(Map.of("rules", rules, "events", events));
    }

    @PostMapping("/alerts/rules")
    public ApiResponse<Map<String, Object>> createRule(@Valid @RequestBody AlertRequest request) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        Integer metric = jdbc.queryForObject("SELECT COUNT(*) FROM semantic_metric WHERE code=? AND enabled=TRUE",
                Integer.class, request.metricCode());
        if (metric == 0) {
            throw ApiException.badRequest("告警必须绑定已启用的语义指标");
        }
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO alert_rule(name,metric_code,operator,"
                    + "threshold_value,channel,enabled,created_by) VALUES(?,?,?,?,?,?,?)", new String[] { "id" });
            ps.setString(1, request.name());
            ps.setString(2, request.metricCode());
            ps.setString(3, request.operator());
            ps.setBigDecimal(4, request.thresholdValue());
            ps.setString(5, request.channel());
            ps.setBoolean(6, request.enabled());
            ps.setLong(7, user.id());
            return ps;
        }, keys);
        return ApiResponse.ok(jdbc.queryForMap("SELECT id,name,metric_code AS \"metricCode\",operator,"
                + "threshold_value AS \"thresholdValue\",channel,enabled FROM alert_rule WHERE id=?",
                keys.getKey().longValue()));
    }

    @PostMapping("/alerts/evaluate")
    public ApiResponse<Map<String, Object>> evaluateAlerts() {
        AuthContext.requireAdmin();
        List<Map<String, Object>> rules = jdbc.queryForList("SELECT * FROM alert_rule WHERE enabled=TRUE");
        int triggered = 0;
        int evaluated = 0;
        for (Map<String, Object> rule : rules) {
            BigDecimal actual = jdbc.query("SELECT metric_value FROM daily_metric WHERE metric_code=? "
                    + "ORDER BY metric_date DESC,id DESC LIMIT 1", rs -> rs.next() ? rs.getBigDecimal(1) : null,
                    rule.get("metric_code"));
            if (actual == null) {
                continue;
            }
            BigDecimal threshold = (BigDecimal) rule.get("threshold_value");
            int comparison = actual.compareTo(threshold);
            boolean matches = switch (rule.get("operator").toString()) {
                case ">" -> comparison > 0;
                case ">=" -> comparison >= 0;
                case "<" -> comparison < 0;
                case "<=" -> comparison <= 0;
                case "=" -> comparison == 0;
                default -> throw ApiException.badRequest("未知告警操作符");
            };
            String status = matches ? "TRIGGERED" : "NORMAL";
            jdbc.update("INSERT INTO alert_event(rule_id,actual_value,status) VALUES(?,?,?)", rule.get("id"), actual,
                    status);
            evaluated++;
            if (matches) {
                triggered++;
            }
        }
        return ApiResponse.ok(Map.of("evaluated", evaluated, "triggered", triggered));
    }

    private String dashboardSelect() {
        return "SELECT d.id,d.user_id AS \"userId\",u.display_name AS \"ownerName\",d.name,d.layout_json AS \"layoutJson\","
                + "d.is_shared AS shared,d.created_at AS \"createdAt\" FROM dashboard_config d "
                + "JOIN app_user u ON u.id=d.user_id";
    }

    public record DashboardRequest(@NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 100000) String layoutJson,
            Boolean shared) {
        public DashboardRequest {
            if (shared == null) {
                shared = false;
            }
        }
    }

    public record AlertRequest(@NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 80) String metricCode,
            @Pattern(regexp = ">=|<=|>|<|=") String operator, @NotNull BigDecimal thresholdValue,
            @Pattern(regexp = "IN_APP|EMAIL|WEBHOOK") String channel, Boolean enabled) {
        public AlertRequest {
            if (enabled == null) {
                enabled = true;
            }
        }
    }
}
