/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Twenty-four hours of explicitly static multi-node/service DEMO data, with no network client calls. */
@Component
@ConditionalOnExpression("${max.data.seed-enabled:true} and ${max.cluster-ops.demo-seed-enabled:true}")
@Order(Ordered.HIGHEST_PRECEDENCE + 40)
public class ClusterOpsDemoSeedService implements ApplicationRunner {

    public static final int DEMO_METRIC_COUNT = 576;

    private static final String MARKER = "cluster_ops.demo.v1";

    private final JdbcTemplate jdbc;

    private final ClusterOpsService operations;

    private final ObjectMapper objectMapper;

    private final boolean dataSeedEnabled;

    private final boolean clusterOpsSeedEnabled;

    public ClusterOpsDemoSeedService(JdbcTemplate jdbc, ClusterOpsService operations, ObjectMapper objectMapper,
            @Value("${max.data.seed-enabled:true}") boolean dataSeedEnabled,
            @Value("${max.cluster-ops.demo-seed-enabled:true}") boolean clusterOpsSeedEnabled) {
        this.jdbc = jdbc;
        this.operations = operations;
        this.objectMapper = objectMapper;
        this.dataSeedEnabled = dataSeedEnabled;
        this.clusterOpsSeedEnabled = clusterOpsSeedEnabled;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments arguments) {
        if (!this.dataSeedEnabled || !this.clusterOpsSeedEnabled || marked()) {
            return;
        }
        List<Long> clusterIds = this.jdbc.query("SELECT id FROM bigdata_cluster WHERE name=?",
                (rs, rowNum) -> rs.getLong(1), ClusterDemoSeedService.DEMO_CLUSTER_NAME);
        if (clusterIds.isEmpty()) {
            return;
        }
        long clusterId = clusterIds.get(0);
        List<Node> nodes = this.jdbc.query("SELECT id,hostname FROM cluster_node WHERE cluster_id=? ORDER BY id LIMIT 5",
                (rs, rowNum) -> new Node(rs.getLong("id"), rs.getString("hostname")), clusterId);
        List<String> services = this.jdbc.query("SELECT service_name FROM cluster_service WHERE cluster_id=? "
                + "AND service_name IN ('demo-hdfs','demo-yarn','demo-hive','demo-kafka') ORDER BY id LIMIT 4",
                (rs, rowNum) -> rs.getString(1), clusterId);
        if (nodes.size() < 2 || services.size() < 2) {
            return;
        }
        seedMetrics(clusterId, nodes, services);
        seedAlerts(clusterId);
        seedDiagnosis(clusterId, nodes.get(0));
        Integer schedules = this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_inspection_schedule WHERE cluster_id=?",
                Integer.class, clusterId);
        if (schedules == null || schedules == 0) {
            this.jdbc.update("INSERT INTO cluster_inspection_schedule(cluster_id,enabled,interval_hours,next_run_at) "
                    + "VALUES(?,FALSE,24,NULL)", clusterId);
        }
        this.operations.seedDemoInspection(clusterId);
        this.jdbc.update("INSERT INTO app_metadata(setting_key,setting_value,updated_at) VALUES(?,?,CURRENT_TIMESTAMP)",
                MARKER, "DEMO_STATIC_NO_NETWORK metrics=" + DEMO_METRIC_COUNT);
    }

    private void seedMetrics(long clusterId, List<Node> nodes, List<String> services) {
        Long existing = this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_metric WHERE cluster_id=? AND source='DEMO'",
                Long.class, clusterId);
        if (existing != null && existing > 0) {
            return;
        }
        LocalDateTime latest = LocalDateTime.now().withNano(0);
        for (int hour = 23; hour >= 0; hour--) {
            LocalDateTime recordedAt = latest.minusHours(hour);
            for (int nodeIndex = 0; nodeIndex < nodes.size(); nodeIndex++) {
                Node node = nodes.get(nodeIndex);
                double cpu = 35 + nodeIndex * 4 + (23 - hour) % 4;
                double memory = 45 + nodeIndex * 3 + (23 - hour) % 5;
                double disk = 50 + nodeIndex * 5 + (23 - hour) % 3;
                double load = 1.5 + nodeIndex + (23 - hour) % 3;
                if (hour == 0 && nodeIndex == 0) {
                    cpu = 92;
                    memory = 82;
                    disk = 80;
                    load = 20;
                }
                else if (hour == 0 && nodeIndex == 1) {
                    memory = 91;
                }
                else if (hour == 0 && nodeIndex == 2) {
                    disk = 96;
                }
                metric(clusterId, node.id(), null, "node_cpu_usage_percent", cpu, "percent", recordedAt);
                metric(clusterId, node.id(), null, "node_memory_usage_percent", memory, "percent", recordedAt);
                metric(clusterId, node.id(), null, "node_disk_usage_percent", disk, "percent", recordedAt);
                metric(clusterId, node.id(), null, "node_load1", load, "ratio", recordedAt);
            }
            for (int serviceIndex = 0; serviceIndex < services.size(); serviceIndex++) {
                double availability = 99.9 - serviceIndex * 0.1;
                if (hour == 0 && serviceIndex == 1) {
                    availability = 97;
                }
                if (hour == 0 && serviceIndex == 2) {
                    availability = 94;
                }
                metric(clusterId, null, services.get(serviceIndex), "service_availability_percent", availability,
                        "percent", recordedAt);
            }
        }
    }

    private void seedAlerts(long clusterId) {
        Long existing = this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_alert WHERE cluster_id=?", Long.class,
                clusterId);
        if (existing != null && existing > 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        this.jdbc.update("INSERT INTO cluster_alert(cluster_id,severity,status,title,detail,metric_name,actual_value,"
                + "threshold_value,created_at) VALUES(?,'CRITICAL','ACTIVE',?,?,?,?,?,?)", clusterId,
                "[DEMO] 磁盘使用率越限：demo-cdh6-node03.invalid",
                "[DEMO] 静态阈值 DISK_THRESHOLD；actual=96，threshold=95；不是实采告警，不证明根因",
                "node_disk_usage_percent", 96, 95, Timestamp.valueOf(now));
        this.jdbc.update("INSERT INTO cluster_alert(cluster_id,severity,status,title,detail,metric_name,actual_value,"
                + "threshold_value,created_at) VALUES(?,'WARN','ACTIVE',?,?,?,?,?,?)", clusterId,
                "[DEMO] 服务可用性低于阈值：demo-yarn",
                "[DEMO] 静态阈值 AVAILABILITY_THRESHOLD；actual=97，threshold=99；不是实采告警",
                "service_availability_percent", 97, 99, Timestamp.valueOf(now));
    }

    private void seedDiagnosis(long clusterId, Node node) {
        Long existing = this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_diagnosis WHERE cluster_id=?", Long.class,
                clusterId);
        if (existing != null && existing > 0) {
            return;
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("demo", true);
        evidence.put("rule", "CPU_LOAD_CORRELATION");
        evidence.put("relationship", "CO_OBSERVED");
        evidence.put("causality", "NOT_ESTABLISHED");
        evidence.put("rootCauseConfirmed", false);
        evidence.put("nodeId", node.id());
        evidence.put("nodeName", node.hostname());
        evidence.put("cpu", Map.of("actualValue", 92, "thresholdValue", 90, "unit", "percent", "source", "DEMO"));
        evidence.put("load1", Map.of("actualValue", 20, "thresholdValue", 15, "unit", "ratio", "source", "DEMO"));
        evidence.put("limitation", "[DEMO] 同现只表示相关性，不证明 CPU 是负载升高的根因");
        this.jdbc.update("INSERT INTO cluster_diagnosis(cluster_id,severity,title,evidence_json,recommendation,status,"
                + "created_by,created_at) VALUES(?,'CRITICAL',?,?,?,'OPEN',NULL,CURRENT_TIMESTAMP)", clusterId,
                "[DEMO] CPU 与负载共同升高（相关性，非根因）", json(evidence),
                "[DEMO] 对照进程、任务队列与 IO 等待进行只读核查；建议确认不会应用任何变更");
    }

    private void metric(long clusterId, Long nodeId, String serviceName, String name, double value, String unit,
            LocalDateTime recordedAt) {
        this.jdbc.update("INSERT INTO cluster_metric(cluster_id,node_id,service_name,metric_name,metric_value,unit,source,"
                + "recorded_at,created_at) VALUES(?,?,?,?,?,?,'DEMO',?,CURRENT_TIMESTAMP)", clusterId, nodeId, serviceName,
                name, value, unit, Timestamp.valueOf(recordedAt));
    }

    private boolean marked() {
        Long count = this.jdbc.queryForObject("SELECT COUNT(*) FROM app_metadata WHERE setting_key=?", Long.class, MARKER);
        return count != null && count > 0;
    }

    private String json(Object value) {
        try {
            return this.objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("DEMO cluster_ops 证据序列化失败", exception);
        }
    }

    private record Node(long id, String hostname) {
    }

}
