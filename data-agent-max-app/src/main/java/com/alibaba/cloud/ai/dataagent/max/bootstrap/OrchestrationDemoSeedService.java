/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Three explicit DEMO DAGs (22 tasks), dependencies, runs and dry-run audits; no connector is injected. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 50)
public class OrchestrationDemoSeedService implements ApplicationRunner {

    public static final String DEMO_CONNECTION_NAME = "[DEMO] Airflow 静态只读连接";

    private static final String[] WORKFLOW_CODES = { "DEMO_SALES_DAILY", "DEMO_CUSTOMER_QUALITY",
            "DEMO_MARKETING_REVIEW" };

    private static final int[] TASK_COUNTS = { 8, 7, 7 };

    private final JdbcTemplate jdbc;

    private final boolean dataSeedEnabled;

    private final boolean orchestrationSeedEnabled;

    public OrchestrationDemoSeedService(JdbcTemplate jdbc,
            @Value("${max.data.seed-enabled:true}") boolean dataSeedEnabled,
            @Value("${max.orchestration.demo-seed-enabled:true}") boolean orchestrationSeedEnabled) {
        this.jdbc = jdbc;
        this.dataSeedEnabled = dataSeedEnabled;
        this.orchestrationSeedEnabled = orchestrationSeedEnabled;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments arguments) {
        if (!dataSeedEnabled || !orchestrationSeedEnabled) {
            return;
        }
        Long adminId = jdbc.query("SELECT id FROM app_user WHERE username='admin'",
                result -> result.next() ? result.getLong(1) : null);
        if (adminId == null) {
            return;
        }
        Long connectionId = jdbc.query("SELECT id FROM orchestration_connection WHERE name=?",
                result -> result.next() ? result.getLong(1) : null, DEMO_CONNECTION_NAME);
        if (connectionId == null) {
            jdbc.update("INSERT INTO orchestration_connection(name,tool,base_url,username,secret_secret,enabled,status,"
                    + "last_message) VALUES(?,'AIRFLOW',?,NULL,NULL,TRUE,'DEMO',?)", DEMO_CONNECTION_NAME,
                    "https://demo-airflow.invalid", "[DEMO] 静态演示；test/sync/mutation 永远 dryRun，零外发");
            connectionId = jdbc.queryForObject("SELECT id FROM orchestration_connection WHERE name=?", Long.class,
                    DEMO_CONNECTION_NAME);
        }
        for (int workflowIndex = 0; workflowIndex < WORKFLOW_CODES.length; workflowIndex++) {
            long workflowId = seedWorkflow(connectionId, adminId, workflowIndex);
            seedTasksAndDependencies(workflowId, adminId, workflowIndex);
            seedRunsAndOperations(workflowId, adminId, workflowIndex);
        }
    }

    private long seedWorkflow(long connectionId, long adminId, int index) {
        String code = WORKFLOW_CODES[index];
        Long id = jdbc.query("SELECT id FROM workflow WHERE code=?", result -> result.next() ? result.getLong(1) : null,
                code);
        if (id != null) {
            return id;
        }
        String[] names = { "[DEMO] 销售日汇总 DAG", "[DEMO] 客户质量校验 DAG", "[DEMO] 营销复盘审批 DAG" };
        String status = index == 2 ? "DRAFT" : "PUBLISHED";
        jdbc.update("INSERT INTO workflow(code,name,description,owner_id,domain_code,connection_id,status,enabled,"
                + "schedule_cron) VALUES(?,?,?,?,'GLOBAL',?,?,?,?)", code, names[index],
                "[DEMO] 静态本地 DAG；运行历史均为 dryRun，不代表任何真实 Airflow 状态", adminId, connectionId, status,
                index == 0, index == 2 ? null : "0 0 2 * * ?");
        return jdbc.queryForObject("SELECT id FROM workflow WHERE code=?", Long.class, code);
    }

    private void seedTasksAndDependencies(long workflowId, long adminId, int workflowIndex) {
        long previousId = -1;
        for (int taskIndex = 1; taskIndex <= TASK_COUNTS[workflowIndex]; taskIndex++) {
            String taskKey = "demo_" + WORKFLOW_CODES[workflowIndex].toLowerCase(java.util.Locale.ROOT) + "_task_"
                    + taskIndex;
            Long taskId = jdbc.query("SELECT id FROM workflow_task WHERE workflow_id=? AND task_key=?",
                    result -> result.next() ? result.getLong(1) : null, workflowId, taskKey);
            if (taskId == null) {
                boolean sql = taskIndex % 2 == 1;
                String definition = sql
                        ? "{\"sql\":\"SELECT id FROM customer LIMIT 10\",\"source\":\"DEMO\",\"staticOnly\":true}"
                        : "{\"script\":\"# DEMO only: no remote execution\",\"source\":\"DEMO\"}";
                jdbc.update("INSERT INTO workflow_task(workflow_id,task_key,name,task_type,definition_json,owner_id,status) "
                        + "VALUES(?,?,?,?,?,?,'DRAFT')", workflowId, taskKey,
                        "[DEMO] " + (sql ? "只读 SQL 元数据任务 " : "静态处理任务 ") + taskIndex,
                        sql ? "SQL" : "PYTHON", definition, adminId);
                taskId = jdbc.queryForObject("SELECT id FROM workflow_task WHERE workflow_id=? AND task_key=?", Long.class,
                        workflowId, taskKey);
            }
            if (previousId > 0) {
                long upstream = previousId;
                long downstream = taskId;
                Integer dependencies = jdbc.queryForObject("SELECT COUNT(*) FROM workflow_dependency WHERE workflow_id=? "
                        + "AND upstream_task_id=? AND downstream_task_id=?", Integer.class, workflowId, upstream, downstream);
                if (dependencies != null && dependencies == 0) {
                    jdbc.update("INSERT INTO workflow_dependency(workflow_id,upstream_task_id,downstream_task_id) "
                            + "VALUES(?,?,?)", workflowId, upstream, downstream);
                }
            }
            previousId = taskId;
        }
    }

    private void seedRunsAndOperations(long workflowId, long adminId, int workflowIndex) {
        for (int index = 1; index <= 2; index++) {
            String runId = UUID.nameUUIDFromBytes(("orchestration-demo-run-" + workflowIndex + "-" + index)
                    .getBytes(StandardCharsets.UTF_8)).toString();
            Integer runs = jdbc.queryForObject("SELECT COUNT(*) FROM workflow_run WHERE id=?", Integer.class, runId);
            LocalDateTime started = LocalDateTime.now().minusDays(workflowIndex * 2L + index);
            if (runs != null && runs == 0) {
                jdbc.update("INSERT INTO workflow_run(id,workflow_id,trigger_type,trigger_user_id,status,started_at,"
                        + "finished_at,evidence_json) VALUES(?,?,'DEMO',?,'DEMO_DRY_RUN',?,?,?)", runId, workflowId, adminId,
                        started, started.plusSeconds(5 + index),
                        "{\"source\":\"DEMO\",\"dryRun\":true,\"remoteChanged\":false,\"externalRequests\":0}");
            }
            String operation = index == 1 ? "PUBLISH" : "RETRY";
            Integer operations = jdbc.queryForObject("SELECT COUNT(*) FROM workflow_operation WHERE workflow_id=? AND run_id=? "
                    + "AND operation_type=?", Integer.class, workflowId, runId, operation);
            if (operations != null && operations == 0) {
                jdbc.update("INSERT INTO workflow_operation(workflow_id,run_id,operation_type,status,dry_run,operator_id,"
                        + "detail,created_at) VALUES(?,?,?,'DEMO_DRY_RUN',TRUE,?,?,?)", workflowId, runId, operation, adminId,
                        "[DEMO] 静态审计证据；未调用远端 API，未改变远端状态", started.plusSeconds(6));
            }
        }
    }
}
