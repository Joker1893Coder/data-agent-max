/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** One explicitly static CDH-shaped DEMO cluster; it never opens a management connection. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class ClusterDemoSeedService implements ApplicationRunner {

    public static final String DEMO_CLUSTER_NAME = "[DEMO] CDH 6.3 静态集群";

    private final JdbcTemplate jdbc;

    private final boolean dataSeedEnabled;

    private final boolean clusterSeedEnabled;

    public ClusterDemoSeedService(JdbcTemplate jdbc, @Value("${max.data.seed-enabled:true}") boolean dataSeedEnabled,
            @Value("${max.cluster.demo-seed-enabled:true}") boolean clusterSeedEnabled) {
        this.jdbc = jdbc;
        this.dataSeedEnabled = dataSeedEnabled;
        this.clusterSeedEnabled = clusterSeedEnabled;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments arguments) {
        if (!dataSeedEnabled || !clusterSeedEnabled) {
            return;
        }
        Long clusterId = jdbc.query("SELECT id FROM bigdata_cluster WHERE name=?", result -> {
            if (!result.next()) {
                return null;
            }
            return result.getLong(1);
        }, DEMO_CLUSTER_NAME);
        if (clusterId == null) {
            jdbc.update("INSERT INTO bigdata_cluster(name,cluster_type,version,description,management_url,"
                    + "management_username,management_password_secret,owner,environment,status,last_check_status,"
                    + "last_check_message,tags) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", DEMO_CLUSTER_NAME, "CDH",
                    "DEMO-6.3", "[DEMO] 静态本地快照，仅用于界面演示，不代表真实集群", "https://demo-cdh6.invalid:7180",
                    null, null, "demo-data-platform", "DEMO", "DEMO", "DEMO",
                    "[DEMO] 未连接、未验证任何真实 Cloudera Manager；所有启停历史均为 dry-run",
                    "DEMO,STATIC_SNAPSHOT,NO_LIVE_CONNECTION");
            clusterId = jdbc.queryForObject("SELECT id FROM bigdata_cluster WHERE name=?", Long.class,
                    DEMO_CLUSTER_NAME);
        }
        seedNodes(clusterId);
        seedServices(clusterId);
        seedOperations(clusterId);
    }

    private void seedNodes(long clusterId) {
        String[][] roles = {
                { "NAMENODE", "RESOURCEMANAGER", "HIVEMETASTORE" },
                { "NAMENODE", "NODEMANAGER", "HIVESERVER2" },
                { "DATANODE", "NODEMANAGER", "IMPALAD" },
                { "DATANODE", "NODEMANAGER", "HBASE REGIONSERVER" },
                { "DATANODE", "KAFKA BROKER", "ZOOKEEPER SERVER" }
        };
        for (int index = 1; index <= 5; index++) {
            String hostname = String.format("demo-cdh6-node%02d.invalid", index);
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM cluster_node WHERE cluster_id=? AND hostname=?", Integer.class, clusterId,
                    hostname);
            if (count != null && count > 0) {
                continue;
            }
            jdbc.update("INSERT INTO cluster_node(cluster_id,hostname,roles,status,cpu_cores,memory_gb,disk_gb,rack,"
                    + "agent_version,last_heartbeat_at,enabled) VALUES(?,?,?,'DEMO',?,?,?,?, 'DEMO-6.3',NULL,TRUE)",
                    clusterId, hostname, String.join(",", roles[index - 1]), 8 + index * 2, 32 + index * 8,
                    500 + index * 250, "/demo/rack-" + (index % 2 + 1));
        }
    }

    private void seedServices(long clusterId) {
        String[] services = { "HDFS", "YARN", "HIVE", "IMPALA", "HBASE", "SPARK", "KAFKA", "ZOOKEEPER" };
        for (int index = 0; index < services.length; index++) {
            String name = "demo-" + services[index].toLowerCase(java.util.Locale.ROOT);
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM cluster_service WHERE cluster_id=? AND service_name=?", Integer.class,
                    clusterId, name);
            if (count != null && count > 0) {
                continue;
            }
            jdbc.update("INSERT INTO cluster_service(cluster_id,service_name,service_type,status,version,ha_enabled,"
                    + "config_json,last_check_at) VALUES(?,?,?,'DEMO','DEMO-6.3',?,?,NULL)", clusterId, name,
                    services[index], index < 3,
                    "{\"source\":\"DEMO\",\"staticSnapshot\":true,\"liveStateChanged\":false}");
        }
    }

    private void seedOperations(long clusterId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM cluster_operation WHERE cluster_id=?", Integer.class,
                clusterId);
        if (count != null && count > 0) {
            return;
        }
        Long adminId = jdbc.query("SELECT id FROM app_user WHERE username='admin'",
                result -> result.next() ? result.getLong(1) : null);
        String[] types = { "START", "STOP", "RESTART", "SYNC", "TEST" };
        for (int index = 1; index <= 20; index++) {
            LocalDateTime started = LocalDateTime.now().minusDays(index).minusMinutes(index);
            jdbc.update("INSERT INTO cluster_operation(cluster_id,operation_type,target,status,dry_run,operator_id,"
                    + "detail,started_at,finished_at) VALUES(?,?,?,'DEMO_DRY_RUN',TRUE,?,?,?,?)", clusterId,
                    types[(index - 1) % types.length], DEMO_CLUSTER_NAME, adminId,
                    "[DEMO] 静态操作历史 #" + index + "；dryRun=true，未请求 CM，未改变任何真实状态", started,
                    started.plusSeconds(1 + index % 20));
        }
    }

}
