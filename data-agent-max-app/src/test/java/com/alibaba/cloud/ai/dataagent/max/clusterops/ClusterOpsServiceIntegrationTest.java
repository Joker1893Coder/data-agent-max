/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.ClusterDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.ClusterOpsDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.permission.PermissionCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = { "max.data.seed-enabled=false", "max.hive.demo-seed-enabled=false",
        "max.cluster.demo-seed-enabled=false", "max.cluster-ops.demo-seed-enabled=false",
        "max.security.demo-role-users-enabled=false", "max.automation.initial-delay-ms=3600000",
        "max.cluster-ops.initial-delay-ms=3600000", "max.cluster-ops.prometheus-timeout-ms=2000",
        "spring.datasource.url=jdbc:h2:mem:cluster-ops-test;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@ActiveProfiles("test")
class ClusterOpsServiceIntegrationTest {

    private static final long ADMIN = 960;

    private static final String SECRET = "prom-test-secret";

    @Autowired
    private ClusterOpsService operations;

    @Autowired
    private ClusterOpsScheduledWorker worker;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    private HttpServer server;

    private final List<String> queries = new ArrayList<>();

    private final List<String> authorizations = new ArrayList<>();

    @BeforeEach
    void setUp() {
        AuthContext.clear();
        this.jdbc.update("DELETE FROM cluster_inspection_schedule");
        this.jdbc.update("DELETE FROM cluster_inspection");
        this.jdbc.update("DELETE FROM cluster_diagnosis");
        this.jdbc.update("DELETE FROM cluster_alert");
        this.jdbc.update("DELETE FROM cluster_metric");
        this.jdbc.update("DELETE FROM cluster_monitor_source");
        this.jdbc.update("DELETE FROM cluster_operation");
        this.jdbc.update("DELETE FROM cluster_node");
        this.jdbc.update("DELETE FROM cluster_service");
        this.jdbc.update("DELETE FROM bigdata_cluster");
        this.jdbc.update("DELETE FROM app_metadata WHERE setting_key='cluster_ops.demo.v1'");
        this.jdbc.update("DELETE FROM app_user WHERE id=?", ADMIN);
        this.jdbc.update("INSERT INTO app_user(id,username,display_name,password_hash,role,region_scope,enabled) "
                + "VALUES(?,?,?,?,?,'*',TRUE)", ADMIN, "cluster_ops_admin", "Cluster Ops Admin", "not-used", "ADMIN");
        admin();
        this.queries.clear();
        this.authorizations.clear();
    }

    @AfterEach
    void tearDown() {
        if (this.server != null) {
            this.server.stop(0);
            this.server = null;
        }
        AuthContext.clear();
    }

    @Test
    void thresholdsCorrelationReportAndAcknowledgementAreDeterministicAndEvidenceBased() {
        long clusterId = cluster("generic-<script>-cluster", "CUSTOM", "CORE");
        long node1 = node(clusterId, "node-01", 8);
        node(clusterId, "node-02", 8);
        service(clusterId, "hdfs");
        LocalDateTime at = LocalDateTime.now(Clock.systemUTC()).minusMinutes(1).withNano(0);
        ClusterOpsService.IngestionResult ingestion = this.operations.ingest(clusterId, List.of(
                metric(node1, null, "node_cpu_usage_percent", 95, "percent", at),
                metric(node1, null, "node_memory_usage_percent", 88, "percent", at),
                metric(node1, null, "node_disk_usage_percent", 96, "percent", at),
                metric(node1, null, "node_load1", 18, "ratio", at),
                metric(null, "hdfs", "target_up", 0, "ratio", at),
                metric(null, "hdfs", "service_error_rate_percent", 7, "percent", at)));
        assertThat(ingestion.persistedSamples()).isEqualTo(6);
        assertThat(ingestion.source()).isEqualTo("MANUAL");
        assertThat(ingestion.alertsCreated()).isEqualTo(5);

        PageResponse<ClusterOpsService.MetricView> secondPage = this.operations.metrics(clusterId, null, null, null,
                null, null, 2, 2);
        assertThat(secondPage.total()).isEqualTo(6);
        assertThat(secondPage.totalPages()).isEqualTo(3);
        assertThat(secondPage.items()).hasSize(2);
        assertThat(secondPage.items()).allSatisfy(metric -> assertThat(metric.source()).isEqualTo("MANUAL"));

        ClusterOpsService.DiagnosisResult diagnosis = this.operations.diagnose(clusterId, 24);
        assertThat(diagnosis.rootCauseConfirmed()).isFalse();
        assertThat(diagnosis.findings()).extracting(view -> evidence(view).get("rule")).contains(
                "CPU_THRESHOLD", "MEMORY_THRESHOLD", "DISK_THRESHOLD", "SCRAPE_TARGET_DOWN", "ERROR_RATE_THRESHOLD");
        ClusterOpsService.DiagnosisView correlation = diagnosis.findings().stream()
                .filter(view -> view.title().contains("共同升高")).findFirst().orElseThrow();
        assertThat(evidence(correlation)).containsEntry("relationship", "CO_OBSERVED")
                .containsEntry("causality", "NOT_ESTABLISHED").containsEntry("rootCauseConfirmed", false);
        assertThat(correlation.changesApplied()).isFalse();
        assertThat(this.operations.alerts(clusterId, "ACTIVE", null, 1, 2).total()).isEqualTo(5);

        ClusterOpsService.InspectionView inspection = this.operations.createInspection(clusterId, 24);
        assertThat(inspection.status()).isEqualTo("READY");
        assertThat(inspection.score()).isLessThan(100);
        assertThat(((Map<?, ?>) inspection.summary()).keySet().stream().map(String::valueOf)).contains(
                "availability", "capacity", "health", "activeAlerts", "findings", "recommendations", "evidence",
                "limitations");
        String html = new String(this.operations.downloadInspection(inspection.id()).content(), StandardCharsets.UTF_8);
        assertThat(html).contains("容量", "可用性", "活动告警", "调优建议", "诊断发现与证据", "证据范围",
                "DETERMINISTIC_STORED_METRICS_ONLY", "相关性不证明根因");
        assertThat(html).contains("generic-&lt;script&gt;-cluster").doesNotContain("generic-<script>-cluster");

        PageResponse<ClusterOpsService.DiagnosisView> recommendations = this.operations.recommendations(clusterId,
                "OPEN", 1, 20);
        long recommendationId = recommendations.items().get(0).id();
        ClusterOpsService.DiagnosisView acknowledged = this.operations.acknowledge(recommendationId, "已人工阅读");
        assertThat(acknowledged.status()).isEqualTo("ACKNOWLEDGED");
        assertThat(evidence(acknowledged)).containsEntry("acknowledgedBy", (int) ADMIN)
                .containsEntry("acknowledgementOnly", true).containsEntry("changesApplied", false);
        ClusterOpsService.DiagnosisView acknowledgedAgain = this.operations.acknowledge(recommendationId, "重复请求");
        assertThat(acknowledgedAgain.evidence()).isEqualTo(acknowledged.evidence());
        this.operations.ingest(clusterId, List.of(metric(node1, null, "node_cpu_usage_percent", 50, "percent",
                LocalDateTime.now(Clock.systemUTC()).minusSeconds(30))));
        assertThat(this.operations.alerts(clusterId, "ACTIVE", null, 1, 20).items())
                .noneMatch(alert -> alert.metricName().equals("node_cpu_usage_percent"))
                .anyMatch(alert -> alert.metricName().equals("node_memory_usage_percent"));
        assertThat(this.operations.overview().totalClusters()).isEqualTo(1);
        assertThat(this.operations.overview().clusters().get(0).clusterType()).isEqualTo("CUSTOM");
    }

    @Test
    void emptyMetricsProduceInsufficientEvidenceInsteadOfFabricatedHealth() {
        long clusterId = cluster("empty-generic", "CUSTOM", "DEV");
        ClusterOpsService.DiagnosisResult diagnosis = this.operations.diagnose(clusterId, 24);
        assertThat(diagnosis.metricSamples()).isZero();
        assertThat(diagnosis.rootCauseConfirmed()).isFalse();
        assertThat(diagnosis.findings()).hasSize(1);
        assertThat(diagnosis.findings().get(0).severity()).isEqualTo("INFO");
        assertThat(evidence(diagnosis.findings().get(0))).containsEntry("metricSamples", 0)
                .containsEntry("rootCauseConfirmed", false);

        ClusterOpsService.InspectionView inspection = this.operations.createInspection(clusterId, 24);
        assertThat(inspection.status()).isEqualTo("READY");
        assertThat(inspection.score()).isNull();
        Map<?, ?> health = (Map<?, ?>) ((Map<?, ?>) inspection.summary()).get("health");
        assertThat(health.get("status")).isEqualTo("INSUFFICIENT_DATA");
        assertThat(health.get("score")).isNull();
        String html = new String(this.operations.downloadInspection(inspection.id()).content(), StandardCharsets.UTF_8);
        assertThat(html).contains("窗口内没有容量指标", "窗口内没有指标，健康分与容量结论不可判定");
    }

    @Test
    void scheduleClaimAndDeterministicInspectionIdAreIdempotent() {
        long clusterId = cluster("scheduled-generic", "OTHER_TECHNOLOGY", "PROD");
        this.operations.ingest(clusterId, List.of(metric(null, "api", "service_availability_percent", 100, "percent",
                LocalDateTime.now(Clock.systemUTC()).minusMinutes(1))));
        ClusterOpsService.ScheduleView enabled = this.operations.updateSchedule(clusterId,
                new ClusterOpsService.ScheduleInput(true, 1));
        ClusterOpsService.ScheduleView repeated = this.operations.updateSchedule(clusterId,
                new ClusterOpsService.ScheduleInput(true, 1));
        assertThat(repeated.nextRunAt()).isEqualTo(enabled.nextRunAt());

        LocalDateTime due = LocalDateTime.now(Clock.systemUTC()).minusMinutes(1).withNano(0);
        this.jdbc.update("UPDATE cluster_inspection_schedule SET next_run_at=? WHERE cluster_id=?",
                java.sql.Timestamp.valueOf(due), clusterId);
        ClusterOpsService.ScheduledInspection candidate = new ClusterOpsService.ScheduledInspection(clusterId, 1, due);
        assertThat(this.operations.findDue(50)).contains(candidate);

        assertThat(this.worker.pollNow()).isEqualTo(1);
        assertThat(this.worker.pollNow()).isZero();
        PageResponse<ClusterOpsService.InspectionView> inspections = this.operations.inspections(clusterId, 1, 20);
        assertThat(inspections.total()).isEqualTo(1);
        assertThat(inspections.items().get(0).createdBy()).isNull();
        assertThat(((Map<?, ?>) inspections.items().get(0).summary()).get("triggerType")).isEqualTo("SCHEDULED");
        assertThat(this.operations.claimScheduled(candidate)).isFalse();
        assertThat(this.operations.runScheduled(candidate).id()).isEqualTo(inspections.items().get(0).id());
        assertThat(this.operations.inspections(clusterId, 1, 20).total()).isEqualTo(1);

        ClusterOpsService.ScheduleView disabled = this.operations.updateSchedule(clusterId,
                new ClusterOpsService.ScheduleInput(false, 1));
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.nextRunAt()).isNull();
    }

    @Test
    void realLoopbackPrometheusCollectionIsReadOnlyBoundedAndSecretSafe() throws Exception {
        long clusterId = cluster("loopback-generic", "CUSTOM", "DEV");
        long nodeId = node(clusterId, "node-01", 8);
        startPrometheusServer();
        String baseUrl = "http://127.0.0.1:" + this.server.getAddress().getPort();
        ClusterOpsService.SourceView source = this.operations.createSource(new ClusterOpsService.SourceInput(clusterId,
                "PROMETHEUS", baseUrl + "/prom/", "prom-read", SECRET, true));
        assertThat(source.endpointUrl()).isEqualTo(baseUrl + "/prom");
        assertThat(source.secretConfigured()).isTrue();
        String storedSecret = this.jdbc.queryForObject("SELECT password_secret FROM cluster_monitor_source WHERE id=?",
                String.class, source.id());
        assertThat(storedSecret).startsWith("v1:").doesNotContain(SECRET);
        assertThat(this.objectMapper.writeValueAsString(source)).doesNotContain(SECRET, "passwordSecret", "password");

        ClusterOpsService.CollectionResult collected = this.operations.collect(clusterId);
        assertThat(collected.status()).isEqualTo("OK");
        assertThat(collected.realRemoteResponse()).isTrue();
        assertThat(collected.queryCount()).isEqualTo(5);
        assertThat(collected.remoteSamples()).isEqualTo(2);
        assertThat(collected.persistedSamples()).isEqualTo(2);
        assertThat(collected.alertsCreated()).isEqualTo(1);
        assertThat(collected.samples()).hasSize(2).allSatisfy(sample -> {
            assertThat(sample.id()).isPositive();
            assertThat(sample.source()).isEqualTo("PROMETHEUS");
            assertThat(sample.recordedAt()).isNotNull();
        });
        PageResponse<ClusterOpsService.MetricView> metrics = this.operations.metrics(clusterId, null, null, null, null,
                null, 1, 20);
        assertThat(metrics.items()).extracting(ClusterOpsService.MetricView::metricName)
                .containsExactlyInAnyOrder("node_cpu_usage_percent", "target_up");
        assertThat(metrics.items()).allSatisfy(metric -> assertThat(metric.source()).isEqualTo("PROMETHEUS"));
        ClusterOpsService.MetricView cpu = metrics.items().stream()
                .filter(metric -> metric.metricName().equals("node_cpu_usage_percent")).findFirst().orElseThrow();
        assertThat(cpu.nodeId()).isEqualTo(nodeId);
        assertThat(cpu.value()).isEqualTo(91.5);
        assertThat(this.queries).hasSize(5).allSatisfy(query -> assertThat(query).doesNotContain("secret"));
        assertThat(this.queries).anySatisfy(query -> assertThat(query).contains("node_cpu_seconds_total"));
        assertThat(this.authorizations).containsOnly("Basic " + Base64.getEncoder()
                .encodeToString(("prom-read:" + SECRET).getBytes(StandardCharsets.UTF_8)));
        this.operations.collect(clusterId);
        assertThat(this.operations.alerts(clusterId, "ACTIVE", null, 1, 20).total()).isEqualTo(1);

        long unconfigured = cluster("unconfigured", "ANOTHER", "DEV");
        int requests = this.queries.size();
        assertThat(this.operations.collect(unconfigured).status()).isEqualTo("CONFIG_REQUIRED");
        assertThat(this.queries).hasSize(requests);
        assertThatThrownBy(() -> this.operations.createSource(new ClusterOpsService.SourceInput(unconfigured,
                "PROMETHEUS", "http://prometheus.example.com", null, null, true))).isInstanceOf(ApiException.class)
                .hasMessageContaining("HTTPS");

        this.operations.createSource(new ClusterOpsService.SourceInput(clusterId, "PROMETHEUS", baseUrl + "/error",
                "prom-read", SECRET, true));
        ClusterOpsService.CollectionResult failed = this.operations.collect(clusterId);
        assertThat(failed.status()).isEqualTo("UNAVAILABLE");
        assertThat(failed.message()).isEqualTo("Prometheus 返回 HTTP 500").doesNotContain(SECRET, "must-not-leak");

        this.operations.createSource(new ClusterOpsService.SourceInput(clusterId, "PROMETHEUS", baseUrl + "/redirect",
                null, null, true));
        ClusterOpsService.CollectionResult redirected = this.operations.collect(clusterId);
        assertThat(redirected.status()).isEqualTo("UNAVAILABLE");
        assertThat(redirected.message()).contains("302");
        assertThat(this.queries.stream().filter(query -> query.startsWith("redirect:")).toList()).hasSize(1);
        assertThat(this.operations.sources(clusterId, 1, 2).total()).isEqualTo(3);
    }

    @Test
    void demoSeedIsExplicit24HourMultiTargetIdempotentAndHasNoOutboundConfiguration() {
        ClusterDemoSeedService clusters = new ClusterDemoSeedService(this.jdbc, true, true);
        clusters.run(new DefaultApplicationArguments());
        ClusterOpsDemoSeedService seed = new ClusterOpsDemoSeedService(this.jdbc, this.operations, this.objectMapper, true,
                true);
        seed.run(new DefaultApplicationArguments());
        seed.run(new DefaultApplicationArguments());

        Long clusterId = this.jdbc.queryForObject("SELECT id FROM bigdata_cluster WHERE name=?", Long.class,
                ClusterDemoSeedService.DEMO_CLUSTER_NAME);
        assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_metric WHERE cluster_id=?", Long.class,
                clusterId)).isEqualTo(ClusterOpsDemoSeedService.DEMO_METRIC_COUNT);
        assertThat(this.jdbc.queryForObject("SELECT COUNT(DISTINCT node_id) FROM cluster_metric WHERE cluster_id=?",
                Long.class, clusterId)).isEqualTo(5);
        assertThat(this.jdbc.queryForObject("SELECT COUNT(DISTINCT service_name) FROM cluster_metric WHERE cluster_id=?",
                Long.class, clusterId)).isEqualTo(4);
        assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_metric WHERE cluster_id=? AND source<>'DEMO'",
                Long.class, clusterId)).isZero();
        assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_alert WHERE cluster_id=? AND title LIKE '[DEMO]%'",
                Long.class, clusterId)).isEqualTo(2);
        assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_diagnosis WHERE cluster_id=? AND title LIKE '[DEMO]%'",
                Long.class, clusterId)).isEqualTo(1);
        assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM cluster_monitor_source WHERE cluster_id=?", Long.class,
                clusterId)).isZero();
        assertThat(this.operations.schedule(clusterId).enabled()).isFalse();
        PageResponse<ClusterOpsService.InspectionView> inspections = this.operations.inspections(clusterId, 1, 20);
        assertThat(inspections.total()).isEqualTo(1);
        assertThat(((Map<?, ?>) inspections.items().get(0).summary()).get("demo")).isEqualTo(true);
        String html = new String(this.operations.downloadInspection(inspections.items().get(0).id()).content(),
                StandardCharsets.UTF_8);
        assertThat(html).contains("DEMO 演示报告", "不代表真实集群", "未发起任何外部采集");
        assertThat(this.operations.collect(clusterId).status()).isEqualTo("CONFIG_REQUIRED");
    }

    @Test
    void endpointPermissionMappingsRemainExplicitAndViewerCannotMutate() {
        assertThat(PermissionCatalog.endpoint("GET", "/api/cluster-ops/overview")).isPresent()
                .get().satisfies(permission -> {
                    assertThat(permission.resource()).isEqualTo("cluster_ops");
                    assertThat(permission.action()).isEqualTo("view");
                });
        assertThat(PermissionCatalog.endpoint("POST", "/api/cluster-ops/clusters/1/collect")).isPresent()
                .get().extracting("action").isEqualTo("sync");
        assertThat(PermissionCatalog.endpoint("GET", "/api/cluster-ops/inspections/abc/download")).isPresent()
                .get().extracting("action").isEqualTo("download");
        assertThat(PermissionCatalog.endpoint("POST", "/api/cluster-ops/unknown")).isEmpty();
        assertThat(PermissionCatalog.defaultAllowed("VIEWER", "cluster_ops", "view")).isTrue();
        assertThat(PermissionCatalog.defaultAllowed("VIEWER", "cluster_ops", "sync")).isFalse();
        assertThat(PermissionCatalog.defaultAllowed("VIEWER", "cluster_ops", "create")).isFalse();
        assertThat(PermissionCatalog.defaultAllowed("DATA_ENGINEER", "cluster_ops", "evaluate")).isTrue();
    }

    private void startPrometheusServer() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
            this.queries.add(path.split("/")[1] + ":" + query);
            this.authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            if (path.startsWith("/error/")) {
                respond(exchange, 500, "{\"error\":\"prom-test-secret must-not-leak\"}");
                return;
            }
            if (path.startsWith("/redirect/")) {
                exchange.getResponseHeaders().set("Location", "/prom/api/v1/query");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod()) || !path.equals("/prom/api/v1/query")) {
                respond(exchange, 404, "{}");
                return;
            }
            String result = "[]";
            if (query.contains("node_cpu_seconds_total")) {
                result = "[{\"metric\":{\"instance\":\"node-01:9100\",\"job\":\"node\"},\"value\":["
                        + Instant.now().getEpochSecond() + ",\"91.5\"]}]";
            }
            else if (query.contains("query=up")) {
                result = "[{\"metric\":{\"instance\":\"node-01:9100\",\"job\":\"hdfs\"},\"value\":["
                        + Instant.now().getEpochSecond() + ",\"1\"]}]";
            }
            respond(exchange, 200, "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":"
                    + result + "}}");
        });
        this.server.start();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private long cluster(String name, String type, String environment) {
        this.jdbc.update("INSERT INTO bigdata_cluster(name,cluster_type,owner,environment,status,tags) VALUES(?,?,?,?,?,?)",
                name, type, "platform", environment, "UNKNOWN", type.equals("CDH") ? "DEMO" : null);
        return this.jdbc.queryForObject("SELECT id FROM bigdata_cluster WHERE name=?", Long.class, name);
    }

    private long node(long clusterId, String hostname, int cores) {
        this.jdbc.update("INSERT INTO cluster_node(cluster_id,hostname,status,cpu_cores,enabled) VALUES(?,?,?,?,TRUE)",
                clusterId, hostname, "UP", cores);
        return this.jdbc.queryForObject("SELECT id FROM cluster_node WHERE cluster_id=? AND hostname=?", Long.class,
                clusterId, hostname);
    }

    private void service(long clusterId, String name) {
        this.jdbc.update("INSERT INTO cluster_service(cluster_id,service_name,service_type,status) VALUES(?,?,?,?)",
                clusterId, name, name.toUpperCase(java.util.Locale.ROOT), "UP");
    }

    private static ClusterOpsService.MetricInput metric(Long nodeId, String serviceName, String name, double value,
            String unit, LocalDateTime at) {
        return new ClusterOpsService.MetricInput(nodeId, serviceName, name, value, unit, at);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> evidence(ClusterOpsService.DiagnosisView view) {
        return (Map<String, Object>) view.evidence();
    }

    private static void admin() {
        AuthContext.clear();
        AuthContext.set(new AuthenticatedSession(new CurrentUser(ADMIN, "cluster_ops_admin", "Cluster Ops Admin",
                "ADMIN", "*"), "test", Instant.now().plusSeconds(300)));
    }

}
