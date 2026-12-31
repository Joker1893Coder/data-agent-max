/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class OverviewController {

    private static final List<String> DEMO_TABLES = List.of("app_user", "model_config", "datasource_config",
            "semantic_metric", "knowledge_document", "query_example", "chat_session", "chat_message", "query_audit",
            "saved_query", "dashboard_config", "report_config", "alert_rule", "alert_event", "customer", "product",
            "sales_order", "order_item", "category_sales_daily", "marketing_campaign", "daily_metric",
            "feature_feedback", "role_policy",
            "hive_table_asset", "hive_lineage_edge", "governance_domain", "governance_glossary",
            "governance_quality_rule", "governance_quality_result", "bigdata_cluster", "cluster_node",
            "cluster_service", "cluster_operation", "hive_column_policy", "hive_column_lineage", "agent_task",
            "agent_step", "semantic_view", "fusion_dataset", "deliverable", "skill", "skill_run", "skill_approval",
            "notification_channel", "notification_delivery", "domain_workspace", "domain_member", "domain_document",
            "rag_chunk", "rag_session", "rag_message", "cluster_monitor_source", "cluster_metric", "cluster_alert",
            "cluster_diagnosis", "cluster_inspection", "cluster_inspection_schedule", "asset_record", "asset_issue",
            "asset_issue_event", "asset_review", "asset_subscription", "model_project", "model_entity", "model_relation",
            "model_generation", "model_validation", "orchestration_connection", "workflow", "workflow_task",
            "workflow_dependency", "workflow_run", "workflow_operation", "ai_scenario", "ai_scenario_run",
            "ai_evaluation");

    private final DashboardService dashboards;
    private final JdbcTemplate jdbc;

    public OverviewController(DashboardService dashboards, JdbcTemplate jdbc) {
        this.dashboards = dashboards;
        this.jdbc = jdbc;
    }

    @GetMapping("/dashboard/summary")
    public ApiResponse<Map<String, Object>> summary() {
        CurrentUser user = AuthContext.current();
        return ApiResponse.ok(dashboards.summary(user));
    }

    @GetMapping("/system/health")
    public ApiResponse<Map<String, Object>> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UP");
        result.put("database", "H2 / PostgreSQL compatibility mode");
        result.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        result.put("javaVersion", System.getProperty("java.version"));
        result.put("orderCount", jdbc.queryForObject("SELECT COUNT(*) FROM sales_order", Long.class));
        result.put("metricCount", jdbc.queryForObject("SELECT COUNT(*) FROM semantic_metric WHERE enabled=TRUE", Long.class));
        result.put("defaultModel", jdbc.queryForObject("SELECT COALESCE(MIN(CASE WHEN is_default=TRUE THEN name END),"
                + "'Local Deterministic') FROM model_config", String.class));
        result.put("version", "1.0.0");
        return ApiResponse.ok(result);
    }

    @GetMapping("/system/demo-stats")
    public ApiResponse<Map<String, Long>> demoStats() {
        AuthContext.current();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : DEMO_TABLES) {
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        return ApiResponse.ok(counts);
    }
}
