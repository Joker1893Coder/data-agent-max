/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.cluster;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.alibaba.cloud.ai.dataagent.max.bootstrap.ClusterDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = { "max.data.seed-enabled=false", "max.hive.demo-seed-enabled=false",
        "max.cluster.demo-seed-enabled=false", "max.security.demo-role-users-enabled=false",
        "spring.datasource.url=jdbc:h2:mem:cluster-service-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@ActiveProfiles("test")
class ClusterServiceIntegrationTest {

    private static final String PASSWORD = "test-only-cm-secret";

    @Autowired
    private ClusterService clusters;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private ClusterManagerClient manager;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM cluster_inspection_schedule");
        jdbc.update("DELETE FROM cluster_inspection");
        jdbc.update("DELETE FROM cluster_diagnosis");
        jdbc.update("DELETE FROM cluster_alert");
        jdbc.update("DELETE FROM cluster_metric");
        jdbc.update("DELETE FROM cluster_monitor_source");
        jdbc.update("DELETE FROM cluster_operation");
        jdbc.update("DELETE FROM cluster_node");
        jdbc.update("DELETE FROM cluster_service");
        jdbc.update("DELETE FROM bigdata_cluster");
    }

    @Test
    void deleteAlsoRemovesOperationalMetadataWithoutTouchingExternalSystems() {
        ClusterService.ClusterView cluster = clusters.create(input("delete-with-ops", "DEV"));
        long id = cluster.id();
        jdbc.update("INSERT INTO cluster_monitor_source(cluster_id,source_type,endpoint_url) VALUES(?,'PROMETHEUS',NULL)", id);
        jdbc.update("INSERT INTO cluster_metric(cluster_id,metric_name,metric_value,source,recorded_at) "
                + "VALUES(?,'cpu',50,'TEST',CURRENT_TIMESTAMP)", id);
        jdbc.update("INSERT INTO cluster_alert(cluster_id,severity,title) VALUES(?,'WARN','test alert')", id);
        jdbc.update("INSERT INTO cluster_diagnosis(cluster_id,severity,title) VALUES(?,'WARN','test diagnosis')", id);
        jdbc.update("INSERT INTO cluster_inspection(id,cluster_id,status) VALUES(? ,?,'READY')", UUID.randomUUID().toString(), id);
        jdbc.update("INSERT INTO cluster_inspection_schedule(cluster_id,enabled) VALUES(?,TRUE)", id);

        clusters.delete(id);

        for (String table : List.of("cluster_monitor_source", "cluster_metric", "cluster_alert", "cluster_diagnosis",
                "cluster_inspection", "cluster_inspection_schedule")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE cluster_id=?", Long.class, id))
                    .isZero();
        }
        assertThatThrownBy(() -> clusters.get(id)).isInstanceOf(ApiException.class);
        verifyNoInteractions(manager);
    }

    @Test
    void crudRealPaginationFiltersAndSecretSafety() throws Exception {
        ClusterService.ClusterView created = clusters.create(new ClusterService.ClusterInput("prod-01", "CDH", "6.3",
                "production", "http://127.0.0.1:7180", "cm-read", PASSWORD, "platform", "PROD", "core"));
        String storedSecret = jdbc.queryForObject("SELECT management_password_secret FROM bigdata_cluster WHERE id=?",
                String.class, created.id());
        assertThat(storedSecret).startsWith("v1:").doesNotContain(PASSWORD);
        String json = objectMapper.writeValueAsString(created);
        assertThat(json).doesNotContain(PASSWORD, "managementPassword", "management_password_secret");
        assertThat(created.status()).isEqualTo("UNKNOWN");

        for (int index = 2; index <= 25; index++) {
            clusters.create(input("prod-" + String.format("%02d", index),
                    index % 2 == 0 ? "PROD" : "DEV"));
        }
        PageResponse<ClusterService.ClusterView> page = clusters.clusters(null, PageRequest.of(2, 10));
        assertThat(page.total()).isEqualTo(25);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.items()).hasSize(10);
        assertThat(page.items().get(0).name()).isEqualTo("prod-11");
        assertThat(clusters.clusters(null)).hasSize(25);
        assertThat(clusters.clusters(null, "DEV", null)).hasSize(12)
                .allSatisfy(cluster -> assertThat(cluster.environment()).isEqualTo("DEV"));
        assertThat(clusters.clusters(null, null, "UNKNOWN", PageRequest.of(3, 10)).items()).hasSize(5);
        assertThat(clusters.clusters("prod-25", null, null)).extracting(ClusterService.ClusterView::id).hasSize(1);

        ClusterService.ClusterView updated = clusters.update(created.id(), new ClusterService.ClusterInput("renamed",
                "CDH", "6.3", "updated", null, null, null, "new-owner", "PROD", "core"));
        assertThat(updated.name()).isEqualTo("renamed");
        assertThat(jdbc.queryForObject("SELECT management_password_secret FROM bigdata_cluster WHERE id=?",
                String.class, created.id())).isEqualTo(storedSecret);
        assertThatThrownBy(() -> clusters.update(created.id(), new ClusterService.ClusterInput("renamed", "CDH", null,
                null, "http://cm.example.com:7180", null, null, "owner", "PROD", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS");

        clusters.delete(created.id());
        assertThatThrownBy(() -> clusters.get(created.id())).isInstanceOf(ApiException.class)
                .hasMessageContaining("集群不存在");
        assertThat(clusters.clusters(null, PageRequest.of(1, 200)).total()).isEqualTo(24);
    }

    @Test
    void everyStartStopRestartIsDryRunAuditedAndNeverCallsManager() {
        ClusterService.ClusterView cluster = clusters.create(new ClusterService.ClusterInput("dry-run-target", "CDH",
                "6.3", null, "https://cm.example.com:7180", "cm-read", PASSWORD, "platform", "PROD", null));
        String status = clusters.get(cluster.id()).status();

        for (String operation : List.of("START", "STOP", "RESTART")) {
            ClusterService.OperationView result = clusters.dryRun(cluster.id(), operation, 42L);
            assertThat(result.dryRun()).isTrue();
            assertThat(result.simulated()).isTrue();
            assertThat(result.realStateChanged()).isFalse();
            assertThat(result.status()).isEqualTo("DRY_RUN");
            assertThat(result.operatorId()).isEqualTo(42L);
            assertThat(result.detail()).contains("未调用", "未改变任何真实集群状态");
        }

        assertThat(clusters.operations(cluster.id())).hasSize(3).allSatisfy(operation -> {
            assertThat(operation.dryRun()).isTrue();
            assertThat(operation.realStateChanged()).isFalse();
        });
        assertThat(clusters.get(cluster.id()).status()).isEqualTo(status);
        verifyNoInteractions(manager);
    }

    @Test
    void syncIsIdempotentAndRemoteFailurePreservesOldSnapshotAndSecrets() {
        ClusterService.ClusterView cluster = clusters.create(new ClusterService.ClusterInput("sync-target", "CDH",
                "6.3", null, "https://cm.example.com:7180", "cm-read", PASSWORD, "platform", "PROD", null));
        ClusterManagerClient.ClusterSnapshot snapshot = new ClusterManagerClient.ClusterSnapshot(
                List.of(node("node-01"), node("node-02")), List.of(service("hdfs"), service("yarn")));
        when(manager.fetchSnapshot(any(), eq("sync-target"))).thenReturn(snapshot);

        assertThat(clusters.sync(cluster.id()).status()).isEqualTo("OK");
        Map<String, Long> nodeIds = clusters.nodes(cluster.id()).stream()
                .collect(Collectors.toMap(ClusterService.NodeView::hostname, ClusterService.NodeView::id));
        Map<String, Long> serviceIds = clusters.services(cluster.id()).stream()
                .collect(Collectors.toMap(ClusterService.ServiceView::serviceName, ClusterService.ServiceView::id));
        clusters.sync(cluster.id());
        assertThat(clusters.nodes(cluster.id())).hasSize(2);
        assertThat(clusters.services(cluster.id())).hasSize(2);
        assertThat(clusters.nodes(cluster.id()).stream()
                .collect(Collectors.toMap(ClusterService.NodeView::hostname, ClusterService.NodeView::id)))
                .isEqualTo(nodeIds);
        assertThat(clusters.services(cluster.id()).stream()
                .collect(Collectors.toMap(ClusterService.ServiceView::serviceName, ClusterService.ServiceView::id)))
                .isEqualTo(serviceIds);

        when(manager.fetchSnapshot(any(), eq("sync-target"))).thenReturn(new ClusterManagerClient.ClusterSnapshot(
                List.of(node("node-01")), List.of(service("hdfs"))));
        clusters.sync(cluster.id());
        assertThat(clusters.nodes(cluster.id())).extracting(ClusterService.NodeView::hostname).containsExactly("node-01");
        assertThat(clusters.services(cluster.id())).extracting(ClusterService.ServiceView::serviceName)
                .containsExactly("hdfs");

        when(manager.fetchSnapshot(any(), eq("sync-target")))
                .thenThrow(new RuntimeException("network failed with password " + PASSWORD));
        ClusterService.SyncResult failed = clusters.sync(cluster.id());
        assertThat(failed.status()).isEqualTo("UNAVAILABLE");
        assertThat(failed.message()).doesNotContain(PASSWORD).contains("旧快照保持不变");
        assertThat(clusters.nodes(cluster.id())).extracting(ClusterService.NodeView::hostname).containsExactly("node-01");
        assertThat(clusters.services(cluster.id())).extracting(ClusterService.ServiceView::serviceName)
                .containsExactly("hdfs");

        ClusterService.ClusterView unconfigured = clusters.create(input("unconfigured", "DEV"));
        clearInvocations(manager);
        assertThat(clusters.test(unconfigured.id()).status()).isEqualTo("CONFIG_REQUIRED");
        assertThat(clusters.sync(unconfigured.id()).status()).isEqualTo("CONFIG_REQUIRED");
        verifyNoInteractions(manager);
    }

    @Test
    void demoSeedIsExplicitAndIdempotentWithRequiredCardinalities() {
        ClusterDemoSeedService seed = new ClusterDemoSeedService(jdbc, true, true);
        seed.run(new DefaultApplicationArguments());
        seed.run(new DefaultApplicationArguments());

        Long clusterId = jdbc.queryForObject("SELECT id FROM bigdata_cluster WHERE name=?", Long.class,
                ClusterDemoSeedService.DEMO_CLUSTER_NAME);
        assertThat(clusterId).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bigdata_cluster", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cluster_node WHERE cluster_id=?", Long.class, clusterId))
                .isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cluster_service WHERE cluster_id=?", Long.class,
                clusterId)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cluster_operation WHERE cluster_id=?", Long.class,
                clusterId)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cluster_operation WHERE cluster_id=? AND dry_run=TRUE "
                + "AND detail LIKE '%DEMO%' AND detail LIKE '%未改变任何真实状态%'", Long.class, clusterId))
                .isEqualTo(20);
        PageResponse<ClusterService.NodeView> nodePage = clusters.nodes(clusterId, PageRequest.of(2, 2));
        assertThat(nodePage.total()).isEqualTo(5);
        assertThat(nodePage.totalPages()).isEqualTo(3);
        assertThat(nodePage.items()).hasSize(2);
        PageResponse<ClusterService.ServiceView> servicePage = clusters.services(clusterId, PageRequest.of(2, 3));
        assertThat(servicePage.total()).isEqualTo(8);
        assertThat(servicePage.totalPages()).isEqualTo(3);
        assertThat(servicePage.items()).hasSize(3);
        PageResponse<ClusterService.OperationView> operationPage = clusters.operations(clusterId, PageRequest.of(3, 6));
        assertThat(operationPage.total()).isEqualTo(20);
        assertThat(operationPage.totalPages()).isEqualTo(4);
        assertThat(operationPage.items()).hasSize(6);
        assertThat(clusters.operations(clusterId, PageRequest.of(4, 6)).items()).hasSize(2);
        assertThat(clusters.nodes(clusterId)).hasSize(5);
        assertThat(clusters.services(clusterId)).hasSize(8);
        assertThat(clusters.operations(clusterId)).hasSize(20);
        ClusterService.ClusterView demo = clusters.get(clusterId);
        assertThat(demo.tags()).contains("DEMO", "NO_LIVE_CONNECTION");
        assertThat(clusters.test(clusterId).status()).isEqualTo("CONFIG_REQUIRED");
        verifyNoInteractions(manager);
    }

    private ClusterService.ClusterInput input(String name, String environment) {
        return new ClusterService.ClusterInput(name, "CDH", "6.3", null, null, null, null, "platform", environment,
                null);
    }

    private ClusterManagerClient.NodeSnapshot node(String hostname) {
        return new ClusterManagerClient.NodeSnapshot(hostname, "DATANODE", "GOOD", 8, BigDecimal.valueOf(32),
                BigDecimal.valueOf(500), "/default", "6.3", LocalDateTime.now(), true);
    }

    private ClusterManagerClient.ServiceSnapshot service(String name) {
        return new ClusterManagerClient.ServiceSnapshot(name, name.toUpperCase(java.util.Locale.ROOT), "GOOD", "6.3",
                true, "{\"source\":\"CM_API_V19\"}");
    }

}
