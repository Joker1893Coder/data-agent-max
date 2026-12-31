/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** H2 does not advance an identity sequence for every explicit seed insert. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class IdentityInitializer implements ApplicationRunner {

    private static final List<String> TABLES = List.of("app_user", "model_config", "datasource_config", "semantic_metric",
            "knowledge_document", "chat_message", "query_audit", "saved_query", "dashboard_config", "report_config",
            "alert_rule", "alert_event", "query_example", "feature_feedback", "customer", "product", "sales_order",
            "order_item", "marketing_campaign", "daily_metric", "role_policy", "hive_table_asset", "hive_lineage_edge",
            "governance_domain", "governance_glossary", "governance_quality_rule", "governance_quality_result",
            "bigdata_cluster", "cluster_node", "cluster_service", "cluster_operation", "hive_column_policy",
            "hive_column_lineage", "agent_step", "semantic_view", "fusion_dataset", "deliverable", "skill",
            "skill_run", "skill_approval", "notification_channel", "notification_delivery", "domain_workspace",
            "domain_document", "rag_chunk", "rag_message", "cluster_monitor_source", "cluster_metric",
            "cluster_alert", "cluster_diagnosis", "asset_record", "asset_issue", "asset_issue_event", "asset_review",
            "model_project", "model_entity", "model_relation", "model_generation", "model_validation",
            "orchestration_connection", "workflow", "workflow_task", "workflow_dependency", "workflow_operation",
            "ai_scenario", "ai_evaluation");

    private final JdbcTemplate jdbc;

    public IdentityInitializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        var calibrated = jdbc.query("SELECT setting_value FROM app_metadata WHERE setting_key='identity_calibration_v5'",
                (rs, rowNum) -> rs.getString(1));
        if (!calibrated.isEmpty()) {
            return;
        }
        for (String table : TABLES) {
            Long maximum = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM " + table, Long.class);
            long next = maximum == null ? 1 : maximum + 1;
            jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH " + next);
        }
        jdbc.update("MERGE INTO app_metadata(setting_key,setting_value,updated_at) KEY(setting_key) "
                + "VALUES('identity_calibration_v5','completed',CURRENT_TIMESTAMP)");
    }
}
