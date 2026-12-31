/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsAnalyzer.Finding;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Local cluster-operations persistence, deterministic analysis and explicit remote reads. */
@Service
public class ClusterOpsService {

    private static final int MAX_INGESTION_SAMPLES = 500;

    private static final int ANALYSIS_SAMPLE_LIMIT = 5000;

    private static final String METRIC_SELECT = "SELECT m.id,m.cluster_id,m.node_id,n.hostname AS node_name,"
            + "m.service_name,m.metric_name,m.metric_value,m.unit,m.source,m.recorded_at,m.created_at "
            + "FROM cluster_metric m LEFT JOIN cluster_node n ON n.id=m.node_id AND n.cluster_id=m.cluster_id ";

    private static final String ALERT_SELECT = "SELECT id,cluster_id,severity,status,title,detail,metric_name,"
            + "actual_value,threshold_value,created_at,acknowledged_by,acknowledged_at FROM cluster_alert ";

    private static final String DIAGNOSIS_SELECT = "SELECT id,cluster_id,severity,title,evidence_json,recommendation,"
            + "status,created_by,created_at FROM cluster_diagnosis ";

    private static final String SOURCE_SELECT = "SELECT id,cluster_id,source_type,endpoint_url,username,password_secret,"
            + "enabled,created_at FROM cluster_monitor_source ";

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final SecretCipher cipher;

    private final PrometheusClient prometheus;

    private final TransactionTemplate transactions;

    private final Clock clock;

    private final RowMapper<MetricView> metricMapper = (rs, rowNum) -> new MetricView(rs.getLong("id"),
            rs.getLong("cluster_id"), nullableLong(rs, "node_id"), rs.getString("node_name"),
            rs.getString("service_name"), rs.getString("metric_name"), rs.getDouble("metric_value"),
            rs.getString("unit"), rs.getString("source"), time(rs, "recorded_at"));

    private final RowMapper<AlertView> alertMapper = (rs, rowNum) -> new AlertView(rs.getLong("id"),
            rs.getLong("cluster_id"), rs.getString("severity"), rs.getString("status"), rs.getString("title"),
            rs.getString("detail"), rs.getString("metric_name"), nullableDouble(rs, "actual_value"),
            nullableDouble(rs, "threshold_value"), time(rs, "created_at"), nullableLong(rs, "acknowledged_by"),
            time(rs, "acknowledged_at"));

    private final RowMapper<DiagnosisView> diagnosisMapper = (rs, rowNum) -> new DiagnosisView(rs.getLong("id"),
            rs.getLong("cluster_id"), rs.getString("severity"), rs.getString("title"),
            parseJson(rs.getString("evidence_json")), rs.getString("recommendation"), rs.getString("status"),
            nullableLong(rs, "created_by"), time(rs, "created_at"));

    private final RowMapper<SourceView> sourceMapper = (rs, rowNum) -> new SourceView(rs.getLong("id"),
            rs.getLong("cluster_id"), rs.getString("source_type"), rs.getString("endpoint_url"),
            rs.getString("username"), rs.getString("password_secret") != null, rs.getBoolean("enabled"),
            time(rs, "created_at"));

    public ClusterOpsService(JdbcTemplate jdbc, ObjectMapper objectMapper, SecretCipher cipher,
            PrometheusClient prometheus, TransactionTemplate transactions, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.cipher = cipher;
        this.prometheus = prometheus;
        this.transactions = transactions;
        this.clock = clock;
    }

    public Overview overview() {
        LocalDateTime since = now().minusHours(24);
        long totalClusters = count("SELECT COUNT(*) FROM bigdata_cluster", List.of());
        long monitored = count("SELECT COUNT(DISTINCT cluster_id) FROM cluster_monitor_source WHERE enabled=TRUE",
                List.of());
        long metrics24h = count("SELECT COUNT(*) FROM cluster_metric WHERE recorded_at>=?", List.of(timestamp(since)));
        long activeAlerts = count("SELECT COUNT(*) FROM cluster_alert WHERE status='ACTIVE'", List.of());
        long criticalAlerts = count("SELECT COUNT(*) FROM cluster_alert WHERE status='ACTIVE' AND severity='CRITICAL'",
                List.of());
        long openRecommendations = count("SELECT COUNT(*) FROM cluster_diagnosis WHERE status='OPEN'", List.of());
        List<ClusterSummary> clusters = this.jdbc.query(
                "SELECT c.id,c.name,c.cluster_type,c.environment,c.status,c.tags,"
                        + "(SELECT COUNT(*) FROM cluster_node n WHERE n.cluster_id=c.id) AS node_count,"
                        + "(SELECT COUNT(*) FROM cluster_service s WHERE s.cluster_id=c.id) AS service_count,"
                        + "(SELECT COUNT(*) FROM cluster_alert a WHERE a.cluster_id=c.id AND a.status='ACTIVE') "
                        + "AS alert_count,"
                        + "(SELECT MAX(m.recorded_at) FROM cluster_metric m WHERE m.cluster_id=c.id) AS latest_metric_at,"
                        + "(SELECT COUNT(*) FROM cluster_monitor_source ms WHERE ms.cluster_id=c.id AND ms.enabled=TRUE) "
                        + "AS source_count,"
                        + "(SELECT i.score FROM cluster_inspection i WHERE i.cluster_id=c.id AND i.status='READY' "
                        + "ORDER BY i.created_at DESC,i.id DESC LIMIT 1) AS latest_score,"
                        + "(SELECT sch.enabled FROM cluster_inspection_schedule sch WHERE sch.cluster_id=c.id) "
                        + "AS schedule_enabled "
                        + "FROM bigdata_cluster c ORDER BY c.id LIMIT 200",
                (rs, rowNum) -> new ClusterSummary(rs.getLong("id"), rs.getString("name"),
                        rs.getString("cluster_type"), rs.getString("environment"), rs.getString("status"),
                        isDemo(rs.getString("tags")), rs.getLong("node_count"), rs.getLong("service_count"),
                        rs.getLong("alert_count"), time(rs, "latest_metric_at"), rs.getLong("source_count") > 0,
                        nullableDouble(rs, "latest_score"), rs.getBoolean("schedule_enabled")));
        return new Overview(totalClusters, monitored, metrics24h, activeAlerts, criticalAlerts, openRecommendations,
                clusters);
    }

    public PageResponse<MetricView> metrics(long clusterId, String metricName, Long nodeId, String serviceName,
            LocalDateTime from, LocalDateTime to, Integer page, Integer size) {
        findCluster(clusterId);
        PageRequest request = PageRequest.of(page, size);
        Filter filter = new Filter();
        filter.where.append("WHERE m.cluster_id=? ");
        filter.arguments.add(clusterId);
        if (metricName != null && !metricName.isBlank()) {
            filter.where.append("AND m.metric_name=? ");
            filter.arguments.add(required(metricName, 120, "指标名称"));
        }
        if (nodeId != null) {
            filter.where.append("AND m.node_id=? ");
            filter.arguments.add(nodeId);
        }
        if (serviceName != null && !serviceName.isBlank()) {
            filter.where.append("AND m.service_name=? ");
            filter.arguments.add(required(serviceName, 120, "服务名称"));
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.badRequest("指标开始时间不能晚于结束时间");
        }
        if (from != null) {
            filter.where.append("AND m.recorded_at>=? ");
            filter.arguments.add(timestamp(from));
        }
        if (to != null) {
            filter.where.append("AND m.recorded_at<=? ");
            filter.arguments.add(timestamp(to));
        }
        long total = count("SELECT COUNT(*) FROM cluster_metric m " + filter.where, filter.arguments);
        List<MetricView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(filter.arguments);
            arguments.add(request.size());
            arguments.add(request.offset());
            items = this.jdbc.query(METRIC_SELECT + filter.where + "ORDER BY m.recorded_at DESC,m.id DESC LIMIT ? OFFSET ?",
                    this.metricMapper, arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    /** Explicit local ingestion never accepts a caller-supplied source or DEMO claim. */
    @Transactional
    public IngestionResult ingest(long clusterId, List<MetricInput> inputs) {
        ClusterRef cluster = findCluster(clusterId);
        if (inputs == null || inputs.isEmpty() || inputs.size() > MAX_INGESTION_SAMPLES) {
            throw ApiException.badRequest("每次必须显式提交 1 到 500 条指标");
        }
        Map<Long, NodeInfo> nodes = nodes(clusterId);
        List<MetricView> inserted = new ArrayList<>();
        for (MetricInput input : inputs) {
            if (input == null || input.value() == null || !Double.isFinite(input.value())
                    || Math.abs(input.value()) > 1_000_000_000_000_000d) {
                throw ApiException.badRequest("指标值必须是绝对值不超过 1e15 的有限数值");
            }
            String name = required(input.metricName(), 120, "指标名称");
            if (!name.matches("[A-Za-z][A-Za-z0-9_.:-]{0,119}")) {
                throw ApiException.badRequest("指标名称只能包含字母、数字、点、下划线、冒号和连字符");
            }
            Long nodeId = input.nodeId();
            NodeInfo node = null;
            if (nodeId != null) {
                node = nodes.get(nodeId);
                if (node == null) {
                    throw ApiException.badRequest("指标节点不属于当前集群");
                }
            }
            LocalDateTime recordedAt = input.recordedAt() == null ? now() : input.recordedAt();
            if (recordedAt.isAfter(now().plusMinutes(5))) {
                throw ApiException.badRequest("指标时间不能晚于当前时间 5 分钟以上");
            }
            String service = optional(input.serviceName(), 120, "服务名称");
            String unit = optional(input.unit(), 30, "指标单位");
            inserted.add(insertMetric(clusterId, nodeId, node == null ? null : node.hostname(), service, name,
                    input.value(), unit, "MANUAL", recordedAt));
        }
        int alerts = evaluateAlerts(inserted);
        audit(clusterId, "OPS_METRIC_INGEST", AuthContext.current().id(), "SUCCEEDED",
                "显式写入 " + inserted.size() + " 条 MANUAL 指标，未请求外部系统");
        return new IngestionResult("OK", inserted.size(), alerts, "MANUAL", now());
    }

    /** A missing endpoint is a configuration result, never a fabricated successful collection. */
    public CollectionResult collect(long clusterId) {
        ClusterRef cluster = findCluster(clusterId);
        List<StoredSource> sources = this.jdbc.query(SOURCE_SELECT + "WHERE cluster_id=? AND enabled=TRUE "
                + "ORDER BY id DESC LIMIT 1", this::mapStoredSource, clusterId);
        if (sources.isEmpty()) {
            String message = "未配置启用的 Prometheus endpoint，未发起网络请求";
            audit(clusterId, "OPS_PROMETHEUS_COLLECT", currentUserId(), "CONFIG_REQUIRED", message);
            return new CollectionResult("CONFIG_REQUIRED", false, message, 0, 0, 0, 0, null, false, List.of());
        }
        StoredSource source = sources.get(0);
        PrometheusClient.Connection connection;
        try {
            if (source.endpointUrl() == null || (source.username() == null) != (source.passwordSecret() == null)) {
                String message = "Prometheus endpoint 或只读凭据配置不完整，未发起网络请求";
                audit(clusterId, "OPS_PROMETHEUS_COLLECT", currentUserId(), "CONFIG_REQUIRED", message);
                return new CollectionResult("CONFIG_REQUIRED", false, message, 0, 0, 0, 0, null, false, List.of());
            }
            connection = new PrometheusClient.Connection(source.endpointUrl(), source.username(),
                    source.passwordSecret() == null ? null : this.cipher.decrypt(source.passwordSecret()));
        }
        catch (RuntimeException exception) {
            String message = "Prometheus 配置或凭据不可用，请由管理员重新保存";
            audit(clusterId, "OPS_PROMETHEUS_COLLECT", currentUserId(), "UNAVAILABLE", message);
            return new CollectionResult("UNAVAILABLE", false, message, 0, 0, 0, 0, null, false, List.of());
        }
        PrometheusClient.QueryResult result;
        try {
            result = this.prometheus.collect(connection);
        }
        catch (RuntimeException exception) {
            String message = safePrometheusError(exception);
            audit(clusterId, "OPS_PROMETHEUS_COLLECT", currentUserId(), "UNAVAILABLE", message);
            return new CollectionResult("UNAVAILABLE", false, message, 0, 0, 0, 0, null, false, List.of());
        }
        CollectionPersistence persisted = this.transactions.execute(status -> persistCollection(clusterId, result));
        if (persisted == null) {
            throw new IllegalStateException("Prometheus 指标事务未返回结果");
        }
        String message = "Prometheus 真实只读响应已处理；执行 " + result.queryCount() + " 个固定查询，保存 "
                + persisted.sampleCount() + " 条实际样本";
        audit(clusterId, "OPS_PROMETHEUS_COLLECT", currentUserId(), "SUCCEEDED", message);
        return new CollectionResult("OK", true, message, result.queryCount(), result.samples().size(),
                persisted.sampleCount(), persisted.alertsCreated(), now(), true, persisted.samples());
    }

    public PageResponse<AlertView> alerts(long clusterId, String status, String severity, Integer page, Integer size) {
        findCluster(clusterId);
        PageRequest request = PageRequest.of(page, size);
        String normalizedStatus = status == null || status.isBlank() ? "ACTIVE" : status.trim().toUpperCase(Locale.ROOT);
        Filter filter = new Filter();
        filter.where.append("WHERE cluster_id=? ");
        filter.arguments.add(clusterId);
        if (!"ALL".equals(normalizedStatus)) {
            filter.where.append("AND status=? ");
            filter.arguments.add(enumText(normalizedStatus, 30, "告警状态"));
        }
        if (severity != null && !severity.isBlank()) {
            filter.where.append("AND severity=? ");
            filter.arguments.add(enumText(severity, 20, "告警级别"));
        }
        long total = count("SELECT COUNT(*) FROM cluster_alert " + filter.where, filter.arguments);
        List<AlertView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(filter.arguments);
            arguments.add(request.size());
            arguments.add(request.offset());
            items = this.jdbc.query(ALERT_SELECT + filter.where + "ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                    this.alertMapper, arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    @Transactional
    public DiagnosisResult diagnose(long clusterId, Integer lookbackHours) {
        ClusterRef cluster = findCluster(clusterId);
        int hours = lookbackHours(lookbackHours);
        MetricSnapshot snapshot = metricSnapshot(clusterId, hours);
        List<Finding> findings = ClusterOpsAnalyzer.analyze(snapshot.latest(), nodeCores(clusterId));
        Long userId = AuthContext.current().id();
        List<DiagnosisView> views = new ArrayList<>();
        for (Finding finding : findings) {
            Map<String, Object> evidence = new LinkedHashMap<>(finding.evidence());
            evidence.put("windowStart", snapshot.from());
            evidence.put("windowEnd", snapshot.to());
            evidence.put("analysisTruncated", snapshot.truncated());
            long id = insert("INSERT INTO cluster_diagnosis(cluster_id,severity,title,evidence_json,recommendation,"
                    + "status,created_by,created_at) VALUES(?,?,?,?,?,'OPEN',?,?)", clusterId, finding.severity(),
                    finding.title(), json(evidence), finding.recommendation(), userId, timestamp(now()));
            views.add(findDiagnosis(id));
        }
        audit(clusterId, "OPS_DIAGNOSE", userId, "SUCCEEDED",
                "本地确定性诊断生成 " + views.size() + " 项发现；未确认根因，未应用调优");
        return new DiagnosisResult("OK", clusterId, snapshot.from(), snapshot.to(), snapshot.all().size(),
                snapshot.truncated(), false, views);
    }

    public PageResponse<DiagnosisView> recommendations(Long clusterId, String status, Integer page, Integer size) {
        PageRequest request = PageRequest.of(page, size);
        Filter filter = new Filter();
        filter.where.append("WHERE 1=1 ");
        if (clusterId != null) {
            findCluster(clusterId);
            filter.where.append("AND cluster_id=? ");
            filter.arguments.add(clusterId);
        }
        String normalized = status == null || status.isBlank() ? "OPEN" : status.trim().toUpperCase(Locale.ROOT);
        if (!"ALL".equals(normalized)) {
            filter.where.append("AND status=? ");
            filter.arguments.add(enumText(normalized, 30, "建议状态"));
        }
        long total = count("SELECT COUNT(*) FROM cluster_diagnosis " + filter.where, filter.arguments);
        List<DiagnosisView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(filter.arguments);
            arguments.add(request.size());
            arguments.add(request.offset());
            items = this.jdbc.query(DIAGNOSIS_SELECT + filter.where + "ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                    this.diagnosisMapper, arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    /** Acknowledgement is deliberately idempotent and never executes a tuning change. */
    @Transactional
    public DiagnosisView acknowledge(long diagnosisId, String note) {
        DiagnosisRecord current = findDiagnosisRecord(diagnosisId);
        if ("ACKNOWLEDGED".equals(current.status())) {
            return findDiagnosis(diagnosisId);
        }
        if (!"OPEN".equals(current.status())) {
            throw ApiException.badRequest("当前建议状态不能确认");
        }
        Long userId = AuthContext.current().id();
        Map<String, Object> evidence = jsonObject(current.evidenceJson());
        evidence.put("acknowledgedBy", userId);
        evidence.put("acknowledgedAt", now());
        evidence.put("acknowledgementNote", optional(note, 500, "确认说明"));
        evidence.put("acknowledgementOnly", true);
        evidence.put("changesApplied", false);
        int changed = this.jdbc.update("UPDATE cluster_diagnosis SET status='ACKNOWLEDGED',evidence_json=? "
                + "WHERE id=? AND status='OPEN'", json(evidence), diagnosisId);
        if (changed != 1) {
            throw ApiException.badRequest("建议状态已变化，请刷新后重试");
        }
        audit(current.clusterId(), "OPS_RECOMMENDATION_ACK", userId, "SUCCEEDED",
                "仅确认建议 #" + diagnosisId + "；未应用任何配置或集群变更");
        return findDiagnosis(diagnosisId);
    }

    public InspectionView createInspection(long clusterId, Integer lookbackHours) {
        Long userId = AuthContext.current().id();
        InspectionView inspection = generateInspection(clusterId, lookbackHours(lookbackHours), "MANUAL", userId, null,
                UUID.randomUUID().toString());
        audit(clusterId, "OPS_INSPECTION", userId, inspection.status(),
                "生成本地 HTML 巡检 " + inspection.id() + "；报告证据来自已存指标");
        return inspection;
    }

    public PageResponse<InspectionView> inspections(Long clusterId, Integer page, Integer size) {
        PageRequest request = PageRequest.of(page, size);
        Filter filter = new Filter();
        filter.where.append("WHERE 1=1 ");
        if (clusterId != null) {
            findCluster(clusterId);
            filter.where.append("AND cluster_id=? ");
            filter.arguments.add(clusterId);
        }
        long total = count("SELECT COUNT(*) FROM cluster_inspection " + filter.where, filter.arguments);
        List<InspectionView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(filter.arguments);
            arguments.add(request.size());
            arguments.add(request.offset());
            items = this.jdbc.query("SELECT id,cluster_id,status,score,summary,created_by,created_at,completed_at "
                    + "FROM cluster_inspection " + filter.where + "ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                    this::mapInspection, arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    public DownloadContent downloadInspection(String id) {
        InspectionContent content = this.jdbc.query(
                "SELECT i.id,i.cluster_id,i.status,i.content,c.name,c.tags FROM cluster_inspection i "
                        + "JOIN bigdata_cluster c ON c.id=i.cluster_id WHERE i.id=?",
                rs -> rs.next() ? new InspectionContent(rs.getString("id"), rs.getLong("cluster_id"),
                        rs.getString("status"), rs.getString("content"), rs.getString("name"), rs.getString("tags"))
                        : null,
                id);
        if (content == null) {
            throw ApiException.notFound("巡检报告不存在");
        }
        if (!"READY".equals(content.status()) || content.content() == null) {
            throw ApiException.badRequest("巡检报告尚未成功生成");
        }
        String filename = "cluster-inspection-" + content.id() + (isDemo(content.tags()) ? "-DEMO" : "") + ".html";
        return new DownloadContent(filename, content.content().getBytes(StandardCharsets.UTF_8));
    }

    @Transactional
    public ScheduleView updateSchedule(long clusterId, ScheduleInput input) {
        ClusterRef cluster = findCluster(clusterId);
        if (input == null || input.enabled() == null) {
            throw ApiException.badRequest("调度启用状态不能为空");
        }
        int interval = input.intervalHours() == null ? 24 : input.intervalHours();
        if (interval < 1 || interval > 168) {
            throw ApiException.badRequest("巡检间隔必须在 1 到 168 小时之间");
        }
        ScheduleRecord current = findSchedule(clusterId);
        boolean enabled = input.enabled();
        LocalDateTime next = null;
        if (enabled) {
            if (current != null && current.enabled() && current.intervalHours() == interval && current.nextRunAt() != null) {
                next = current.nextRunAt();
            }
            else {
                next = now().plusHours(interval);
            }
        }
        int changed = this.jdbc.update("UPDATE cluster_inspection_schedule SET enabled=?,interval_hours=?,next_run_at=?,"
                + "updated_at=? WHERE cluster_id=?", enabled, interval, timestamp(next), timestamp(now()), clusterId);
        if (changed == 0) {
            this.jdbc.update("INSERT INTO cluster_inspection_schedule(cluster_id,enabled,interval_hours,next_run_at,updated_at) "
                    + "VALUES(?,?,?,?,?)", clusterId, enabled, interval, timestamp(next), timestamp(now()));
        }
        audit(clusterId, "OPS_SCHEDULE_UPDATE", AuthContext.current().id(), "SUCCEEDED",
                "巡检调度 enabled=" + enabled + "，intervalHours=" + interval + "；调度仅生成报告，不隐式采集");
        return schedule(clusterId);
    }

    public ScheduleView schedule(long clusterId) {
        findCluster(clusterId);
        ScheduleRecord record = findSchedule(clusterId);
        return record == null ? new ScheduleView(clusterId, false, 24, null, null)
                : new ScheduleView(record.clusterId(), record.enabled(), record.intervalHours(), record.nextRunAt(),
                        record.updatedAt());
    }

    public List<ScheduledInspection> findDue(int limit) {
        int bounded = Math.max(1, Math.min(200, limit));
        return this.jdbc.query("SELECT cluster_id,interval_hours,next_run_at FROM cluster_inspection_schedule "
                + "WHERE enabled=TRUE AND next_run_at IS NOT NULL AND next_run_at<=? ORDER BY next_run_at,cluster_id "
                + "LIMIT ?", (rs, rowNum) -> new ScheduledInspection(rs.getLong("cluster_id"), rs.getInt("interval_hours"),
                        time(rs, "next_run_at")), timestamp(now()), bounded);
    }

    /** Compare-and-swap claim: only one application instance can advance a due timestamp. */
    public boolean claimScheduled(ScheduledInspection candidate) {
        if (candidate == null || candidate.nextRunAt() == null) {
            return false;
        }
        LocalDateTime next = now().plusHours(candidate.intervalHours());
        return this.jdbc.update("UPDATE cluster_inspection_schedule SET next_run_at=?,updated_at=? WHERE cluster_id=? "
                + "AND enabled=TRUE AND interval_hours=? AND next_run_at=?", timestamp(next), timestamp(now()),
                candidate.clusterId(), candidate.intervalHours(), timestamp(candidate.nextRunAt())) == 1;
    }

    /** Deterministic report identity gives a second idempotency boundary after the atomic claim. */
    public InspectionView runScheduled(ScheduledInspection candidate) {
        String id = scheduledInspectionId(candidate.clusterId(), candidate.nextRunAt());
        InspectionView existing = findInspectionOrNull(id);
        if (existing != null) {
            return existing;
        }
        InspectionView result = generateInspection(candidate.clusterId(), 24, "SCHEDULED", null, candidate.nextRunAt(), id);
        audit(candidate.clusterId(), "OPS_SCHEDULED_INSPECTION", null, result.status(),
                "到期时间 " + candidate.nextRunAt() + " 的巡检已处理；未发起远程采集");
        return result;
    }

    public PageResponse<SourceView> sources(Long clusterId, Integer page, Integer size) {
        PageRequest request = PageRequest.of(page, size);
        Filter filter = new Filter();
        filter.where.append("WHERE 1=1 ");
        if (clusterId != null) {
            findCluster(clusterId);
            filter.where.append("AND cluster_id=? ");
            filter.arguments.add(clusterId);
        }
        long total = count("SELECT COUNT(*) FROM cluster_monitor_source " + filter.where, filter.arguments);
        List<SourceView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(filter.arguments);
            arguments.add(request.size());
            arguments.add(request.offset());
            items = this.jdbc.query(SOURCE_SELECT + filter.where + "ORDER BY id DESC LIMIT ? OFFSET ?", this.sourceMapper,
                    arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    @Transactional
    public SourceView createSource(SourceInput input) {
        if (input == null) {
            throw ApiException.badRequest("监控来源请求不能为空");
        }
        ClusterRef cluster = findCluster(input.clusterId());
        String type = input.sourceType() == null || input.sourceType().isBlank() ? "PROMETHEUS"
                : input.sourceType().trim().toUpperCase(Locale.ROOT);
        if (!"PROMETHEUS".equals(type)) {
            throw ApiException.badRequest("当前仅支持 PROMETHEUS 真实只读来源");
        }
        if (input.endpointUrl() != null && input.endpointUrl().trim().length() > 1000) {
            throw ApiException.badRequest("Prometheus 地址长度不能超过 1000 个字符");
        }
        String endpoint;
        try {
            endpoint = PrometheusClient.normalizeEndpointUrl(input.endpointUrl());
        }
        catch (IllegalArgumentException exception) {
            throw ApiException.badRequest(exception.getMessage());
        }
        String username = optional(input.username(), 120, "Prometheus 账号");
        if (username != null && (username.contains(":") || username.chars().anyMatch(Character::isISOControl))) {
            throw ApiException.badRequest("Prometheus 账号不能包含冒号或控制字符");
        }
        String password = input.password();
        if (password != null && password.length() > 512) {
            throw ApiException.badRequest("Prometheus 密码长度不能超过 512 个字符");
        }
        if ((username == null) != (password == null || password.isBlank())) {
            throw ApiException.badRequest("Prometheus 只读账号和密码必须同时提供或同时留空");
        }
        String secret = password == null || password.isBlank() ? null : this.cipher.encrypt(password);
        boolean enabled = input.enabled() == null || input.enabled();
        long id = insert("INSERT INTO cluster_monitor_source(cluster_id,source_type,endpoint_url,username,password_secret,"
                + "enabled,created_at) VALUES(?,?,?,?,?,?,?)", cluster.id(), type, endpoint, username, secret, enabled,
                timestamp(now()));
        audit(cluster.id(), "OPS_SOURCE_CREATE", AuthContext.current().id(), "SUCCEEDED",
                "创建 Prometheus 只读来源 #" + id + "；凭据已加密，未测试连接");
        return findSource(id);
    }

    @Transactional
    public void deleteSource(long id) {
        StoredSource source = findStoredSource(id);
        this.jdbc.update("DELETE FROM cluster_monitor_source WHERE id=?", id);
        audit(source.clusterId(), "OPS_SOURCE_DELETE", AuthContext.current().id(), "SUCCEEDED",
                "删除监控来源 #" + id + "；未请求外部系统");
    }

    /** Used only by the local DEMO seeder; no monitor source or network request is created. */
    public InspectionView seedDemoInspection(long clusterId) {
        String id = UUID.nameUUIDFromBytes(("cluster-ops-demo-v1:" + clusterId).getBytes(StandardCharsets.UTF_8))
                .toString();
        InspectionView existing = findInspectionOrNull(id);
        return existing != null ? existing
                : generateInspection(clusterId, 24, "DEMO", null, null, id);
    }

    private CollectionPersistence persistCollection(long clusterId, PrometheusClient.QueryResult result) {
        Map<Long, NodeInfo> nodes = nodes(clusterId);
        Map<String, NodeInfo> byHostname = new LinkedHashMap<>();
        nodes.values().forEach(node -> byHostname.put(node.hostname().toLowerCase(Locale.ROOT), node));
        List<MetricView> inserted = new ArrayList<>();
        for (PrometheusClient.Sample sample : result.samples()) {
            NodeInfo node = resolveNode(sample.instance(), byHostname);
            inserted.add(insertMetric(clusterId, node == null ? null : node.id(), node == null ? null : node.hostname(),
                    sample.serviceName(), sample.metricName(), sample.value(), sample.unit(), "PROMETHEUS",
                    sample.recordedAt()));
        }
        int alerts = evaluateAlerts(inserted);
        return new CollectionPersistence(inserted.size(), alerts, inserted);
    }

    private InspectionView generateInspection(long clusterId, int hours, String triggerType, Long userId,
            LocalDateTime scheduledFor, String id) {
        ClusterRef cluster = findCluster(clusterId);
        this.jdbc.update("INSERT INTO cluster_inspection(id,cluster_id,status,created_by,created_at) "
                + "VALUES(?,?,'RUNNING',?,?)", id, clusterId, userId, timestamp(now()));
        try {
            MetricSnapshot snapshot = metricSnapshot(clusterId, hours);
            ReportData report = buildReport(cluster, snapshot, triggerType, scheduledFor);
            this.jdbc.update("UPDATE cluster_inspection SET status='READY',score=?,summary=?,content=?,"
                    + "completed_at=? WHERE id=?", report.health().score(), json(report),
                    ClusterOpsReportRenderer.render(report), timestamp(now()), id);
        }
        catch (RuntimeException exception) {
            String safeSummary = json(Map.of("status", "FAILED", "message", "巡检生成失败，请检查本地指标和数据库状态",
                    "changesApplied", false));
            this.jdbc.update("UPDATE cluster_inspection SET status='FAILED',summary=?,content=NULL,completed_at=? "
                    + "WHERE id=?", safeSummary, timestamp(now()), id);
        }
        return findInspection(id);
    }

    private ReportData buildReport(ClusterRef cluster, MetricSnapshot snapshot, String triggerType,
            LocalDateTime scheduledFor) {
        List<NodeStatus> nodeStatuses = this.jdbc.query("SELECT id,hostname,status,cpu_cores FROM cluster_node "
                + "WHERE cluster_id=? ORDER BY id", (rs, rowNum) -> new NodeStatus(rs.getLong("id"),
                        rs.getString("hostname"), rs.getString("status"), (Integer) rs.getObject("cpu_cores")), cluster.id());
        List<ServiceStatus> serviceStatuses = this.jdbc.query("SELECT service_name,service_type,status FROM cluster_service "
                + "WHERE cluster_id=? ORDER BY id", (rs, rowNum) -> new ServiceStatus(rs.getString("service_name"),
                        rs.getString("service_type"), rs.getString("status")), cluster.id());
        List<AlertView> activeAlerts = this.jdbc.query(ALERT_SELECT
                + "WHERE cluster_id=? AND status='ACTIVE' ORDER BY created_at DESC,id DESC LIMIT 100", this.alertMapper,
                cluster.id());
        List<Finding> findings = ClusterOpsAnalyzer.analyze(snapshot.latest(), nodeCores(cluster.id()));
        List<MetricView> capacity = snapshot.latest().stream()
                .filter(metric -> Set.of("node_cpu_usage_percent", "node_memory_usage_percent", "node_disk_usage_percent",
                        "node_load1", "heap_usage_percent", "disk_io_utilization_percent").contains(metric.metricName()))
                .toList();
        List<MetricView> availabilityMetrics = snapshot.latest().stream()
                .filter(metric -> Set.of("target_up", "service_availability_percent", "node_availability_percent")
                        .contains(metric.metricName()))
                .toList();
        Double metricAvailability = availabilityMetrics.isEmpty() ? null
                : round(availabilityMetrics.stream()
                        .mapToDouble(metric -> "target_up".equals(metric.metricName()) ? metric.value() * 100 : metric.value())
                        .average().orElse(0));
        Double snapshotAvailability = snapshotAvailability(nodeStatuses, serviceStatuses);
        HealthInfo health = health(snapshot.all().size(), activeAlerts, findings);
        List<Map<String, Object>> recommendations = findings.stream().map(finding -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", finding.code());
            item.put("severity", finding.severity());
            item.put("recommendation", finding.recommendation());
            item.put("applied", false);
            item.put("requiresAcknowledgement", true);
            return item;
        }).toList();
        List<String> limitations = new ArrayList<>();
        limitations.add("诊断是确定性阈值与同现分析，相关性不证明根因");
        limitations.add("建议仅供人工评审，报告生成与确认均不会应用配置变更");
        if (snapshot.all().isEmpty()) {
            limitations.add("窗口内没有指标，健康分与容量结论不可判定");
        }
        if (metricAvailability == null) {
            limitations.add("没有可用性指标；注册表状态不等同于实时 SLA");
        }
        if (isDemo(cluster.tags())) {
            limitations.add("DEMO：全部指标、告警、发现与分数均为本地演示数据，不代表真实集群");
        }
        List<Long> metricIds = snapshot.all().stream().limit(100).map(MetricView::id).toList();
        List<String> sources = snapshot.all().stream().map(MetricView::source).distinct().sorted().toList();
        EvidenceInfo evidence = new EvidenceInfo(snapshot.all().size(), snapshot.latest().size(), snapshot.truncated(),
                metricIds, sources, ClusterOpsAnalyzer.thresholdEvidence(), true, false,
                "DETERMINISTIC_STORED_METRICS_ONLY");
        AvailabilityInfo availability = new AvailabilityInfo(nodeStatuses, serviceStatuses, availabilityMetrics,
                metricAvailability, snapshotAvailability);
        ClusterInfo clusterInfo = new ClusterInfo(cluster.id(), cluster.name(), cluster.type(), cluster.environment(),
                cluster.status(), isDemo(cluster.tags()));
        return new ReportData(1, isDemo(cluster.tags()), clusterInfo, snapshot.from(), snapshot.to(), now(), triggerType,
                scheduledFor, availability, capacity, health, activeAlerts, findings, recommendations, evidence, limitations);
    }

    private static HealthInfo health(int metricSamples, List<AlertView> alerts, List<Finding> findings) {
        if (metricSamples == 0) {
            return new HealthInfo(null, "INSUFFICIENT_DATA", Map.of());
        }
        long criticalAlerts = alerts.stream().filter(alert -> "CRITICAL".equals(alert.severity())).count();
        long warningAlerts = alerts.stream().filter(alert -> "WARN".equals(alert.severity())).count();
        long criticalFindings = findings.stream().filter(finding -> "CRITICAL".equals(finding.severity())).count();
        long warningFindings = findings.stream().filter(finding -> "WARN".equals(finding.severity())).count();
        double criticalAlertPenalty = Math.min(30, criticalAlerts * 15d);
        double warningAlertPenalty = Math.min(15, warningAlerts * 5d);
        double criticalFindingPenalty = Math.min(30, criticalFindings * 15d);
        double warningFindingPenalty = Math.min(15, warningFindings * 5d);
        double score = round(Math.max(0,
                100 - criticalAlertPenalty - warningAlertPenalty - criticalFindingPenalty - warningFindingPenalty));
        String status = criticalAlerts + criticalFindings > 0 ? "CRITICAL"
                : warningAlerts + warningFindings > 0 ? "ATTENTION" : "HEALTHY";
        Map<String, Object> penalties = new LinkedHashMap<>();
        penalties.put("criticalAlerts", criticalAlertPenalty);
        penalties.put("warningAlerts", warningAlertPenalty);
        penalties.put("criticalFindings", criticalFindingPenalty);
        penalties.put("warningFindings", warningFindingPenalty);
        return new HealthInfo(score, status, penalties);
    }

    private static Double snapshotAvailability(List<NodeStatus> nodes, List<ServiceStatus> services) {
        long known = nodes.stream().filter(node -> knownAvailability(node.status())).count()
                + services.stream().filter(service -> knownAvailability(service.status())).count();
        if (known == 0) {
            return null;
        }
        long available = nodes.stream().filter(node -> available(node.status())).count()
                + services.stream().filter(service -> available(service.status())).count();
        return round(available * 100d / known);
    }

    private static boolean knownAvailability(String status) {
        if (status == null || "UNKNOWN".equalsIgnoreCase(status) || "DEMO".equalsIgnoreCase(status)) {
            return false;
        }
        return true;
    }

    private static boolean available(String status) {
        return status != null && Set.of("AVAILABLE", "UP", "RUNNING", "GOOD", "HEALTHY", "STARTED", "OK")
                .contains(status.toUpperCase(Locale.ROOT));
    }

    private MetricSnapshot metricSnapshot(long clusterId, int hours) {
        LocalDateTime to = now();
        LocalDateTime from = to.minusHours(hours);
        List<MetricView> all = this.jdbc.query(METRIC_SELECT
                + "WHERE m.cluster_id=? AND m.recorded_at>=? AND m.recorded_at<=? "
                + "ORDER BY m.recorded_at DESC,m.id DESC LIMIT " + (ANALYSIS_SAMPLE_LIMIT + 1), this.metricMapper,
                clusterId, timestamp(from), timestamp(to));
        boolean truncated = all.size() > ANALYSIS_SAMPLE_LIMIT;
        if (truncated) {
            all = new ArrayList<>(all.subList(0, ANALYSIS_SAMPLE_LIMIT));
        }
        Map<String, MetricView> latest = new LinkedHashMap<>();
        for (MetricView metric : all) {
            String key = String.valueOf(metric.nodeId()) + "\u0000" + metric.serviceName() + "\u0000"
                    + metric.metricName();
            latest.putIfAbsent(key, metric);
        }
        return new MetricSnapshot(from, to, List.copyOf(all), List.copyOf(latest.values()), truncated);
    }

    private int evaluateAlerts(List<MetricView> metrics) {
        int created = 0;
        for (MetricView metric : metrics) {
            Finding finding = ClusterOpsAnalyzer.evaluate(metric);
            String title = ClusterOpsAnalyzer.alertTitle(metric);
            if (finding == null) {
                if (title != null) {
                    // Target is part of the deterministic title, so one healthy node cannot clear another's alert.
                    this.jdbc.update("UPDATE cluster_alert SET status='RESOLVED',actual_value=?,detail=? "
                            + "WHERE cluster_id=? AND status='ACTIVE' AND metric_name=? AND title=?", metric.value(),
                            "该节点/服务的最新指标已恢复到静态阈值内；仅更新本地告警状态", metric.clusterId(),
                            metric.metricName(), title);
                }
                continue;
            }
            double threshold = ((Number) finding.evidence().get("thresholdValue")).doubleValue();
            List<Long> existing = this.jdbc.query("SELECT id FROM cluster_alert WHERE cluster_id=? AND status='ACTIVE' "
                    + "AND metric_name=? AND title=? ORDER BY id", (rs, rowNum) -> rs.getLong(1), metric.clusterId(),
                    metric.metricName(), title);
            String detail = "确定性阈值 " + finding.code() + "；actual=" + metric.value() + "，threshold=" + threshold
                    + "，source=" + metric.source() + "，recordedAt=" + metric.recordedAt() + "；不证明根因";
            if (existing.isEmpty()) {
                this.jdbc.update("INSERT INTO cluster_alert(cluster_id,severity,status,title,detail,metric_name,"
                        + "actual_value,threshold_value,created_at) VALUES(?,?,'ACTIVE',?,?,?,?,?,?)", metric.clusterId(),
                        finding.severity(), title, detail, metric.metricName(), metric.value(), threshold,
                        timestamp(metric.recordedAt()));
                created++;
            }
            else {
                this.jdbc.update("UPDATE cluster_alert SET severity=?,detail=?,actual_value=?,threshold_value=? WHERE id=?",
                        finding.severity(), detail, metric.value(), threshold, existing.get(0));
            }
        }
        return created;
    }

    private MetricView insertMetric(long clusterId, Long nodeId, String nodeName, String serviceName, String name,
            double value, String unit, String source, LocalDateTime recordedAt) {
        long id = insert("INSERT INTO cluster_metric(cluster_id,node_id,service_name,metric_name,metric_value,unit,source,"
                + "recorded_at,created_at) VALUES(?,?,?,?,?,?,?,?,?)", clusterId, nodeId, serviceName, name, value, unit,
                source, timestamp(recordedAt), timestamp(now()));
        return new MetricView(id, clusterId, nodeId, nodeName, serviceName, name, value, unit, source, recordedAt);
    }

    private Map<Long, NodeInfo> nodes(long clusterId) {
        return this.jdbc.query("SELECT id,hostname,cpu_cores FROM cluster_node WHERE cluster_id=? ORDER BY id", rs -> {
            Map<Long, NodeInfo> result = new LinkedHashMap<>();
            while (rs.next()) {
                long id = rs.getLong("id");
                result.put(id, new NodeInfo(id, rs.getString("hostname"), (Integer) rs.getObject("cpu_cores")));
            }
            return result;
        }, clusterId);
    }

    private Map<Long, Integer> nodeCores(long clusterId) {
        Map<Long, Integer> result = new LinkedHashMap<>();
        nodes(clusterId).forEach((id, node) -> {
            if (node.cpuCores() != null) {
                result.put(id, node.cpuCores());
            }
        });
        return result;
    }

    private static NodeInfo resolveNode(String instance, Map<String, NodeInfo> nodes) {
        if (instance == null) {
            return null;
        }
        NodeInfo exact = nodes.get(instance.toLowerCase(Locale.ROOT));
        if (exact != null) {
            return exact;
        }
        String hostname = instance;
        if (hostname.startsWith("[") && hostname.contains("]")) {
            hostname = hostname.substring(1, hostname.indexOf(']'));
        }
        else {
            int colon = hostname.lastIndexOf(':');
            if (colon > 0 && hostname.indexOf(':') == colon && hostname.substring(colon + 1).matches("[0-9]+")) {
                hostname = hostname.substring(0, colon);
            }
        }
        return nodes.get(hostname.toLowerCase(Locale.ROOT));
    }

    private ClusterRef findCluster(long id) {
        List<ClusterRef> found = this.jdbc.query("SELECT id,name,cluster_type,environment,status,tags FROM bigdata_cluster "
                + "WHERE id=?", (rs, rowNum) -> new ClusterRef(rs.getLong("id"), rs.getString("name"),
                        rs.getString("cluster_type"), rs.getString("environment"), rs.getString("status"),
                        rs.getString("tags")), id);
        if (found.isEmpty()) {
            throw ApiException.notFound("集群不存在: " + id);
        }
        return found.get(0);
    }

    private SourceView findSource(long id) {
        return this.jdbc.query(SOURCE_SELECT + "WHERE id=?", this.sourceMapper, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("监控来源不存在"));
    }

    private StoredSource findStoredSource(long id) {
        List<StoredSource> found = this.jdbc.query(SOURCE_SELECT + "WHERE id=?", this::mapStoredSource, id);
        if (found.isEmpty()) {
            throw ApiException.notFound("监控来源不存在");
        }
        return found.get(0);
    }

    private StoredSource mapStoredSource(ResultSet rs, int rowNum) throws SQLException {
        return new StoredSource(rs.getLong("id"), rs.getLong("cluster_id"), rs.getString("source_type"),
                rs.getString("endpoint_url"), rs.getString("username"), rs.getString("password_secret"),
                rs.getBoolean("enabled"), time(rs, "created_at"));
    }

    private DiagnosisView findDiagnosis(long id) {
        return this.jdbc.query(DIAGNOSIS_SELECT + "WHERE id=?", this.diagnosisMapper, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("诊断建议不存在"));
    }

    private DiagnosisRecord findDiagnosisRecord(long id) {
        List<DiagnosisRecord> found = this.jdbc.query("SELECT id,cluster_id,status,evidence_json FROM cluster_diagnosis "
                + "WHERE id=?", (rs, rowNum) -> new DiagnosisRecord(rs.getLong("id"), rs.getLong("cluster_id"),
                        rs.getString("status"), rs.getString("evidence_json")), id);
        if (found.isEmpty()) {
            throw ApiException.notFound("诊断建议不存在");
        }
        return found.get(0);
    }

    private InspectionView findInspection(String id) {
        InspectionView found = findInspectionOrNull(id);
        if (found == null) {
            throw ApiException.notFound("巡检报告不存在");
        }
        return found;
    }

    private InspectionView findInspectionOrNull(String id) {
        List<InspectionView> found = this.jdbc.query("SELECT id,cluster_id,status,score,summary,created_by,created_at,"
                + "completed_at FROM cluster_inspection WHERE id=?", this::mapInspection, id);
        return found.isEmpty() ? null : found.get(0);
    }

    private InspectionView mapInspection(ResultSet rs, int rowNum) throws SQLException {
        return new InspectionView(rs.getString("id"), rs.getLong("cluster_id"), rs.getString("status"),
                nullableDouble(rs, "score"), parseJson(rs.getString("summary")), nullableLong(rs, "created_by"),
                time(rs, "created_at"), time(rs, "completed_at"));
    }

    private ScheduleRecord findSchedule(long clusterId) {
        List<ScheduleRecord> found = this.jdbc.query("SELECT cluster_id,enabled,interval_hours,next_run_at,updated_at "
                + "FROM cluster_inspection_schedule WHERE cluster_id=?", (rs, rowNum) -> new ScheduleRecord(
                        rs.getLong("cluster_id"), rs.getBoolean("enabled"), rs.getInt("interval_hours"),
                        time(rs, "next_run_at"), time(rs, "updated_at")), clusterId);
        return found.isEmpty() ? null : found.get(0);
    }

    private void audit(long clusterId, String operationType, Long operatorId, String status, String detail) {
        this.jdbc.update("INSERT INTO cluster_operation(cluster_id,operation_type,target,status,dry_run,operator_id,detail,"
                + "started_at,finished_at) SELECT id,?,name,?,TRUE,?,?,?,? FROM bigdata_cluster WHERE id=?", operationType,
                status, operatorId, detail, timestamp(now()), timestamp(now()), clusterId);
    }

    private long insert(String sql, Object... arguments) {
        KeyHolder keys = new GeneratedKeyHolder();
        this.jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[] { "id" });
            for (int index = 0; index < arguments.length; index++) {
                statement.setObject(index + 1, arguments[index]);
            }
            return statement;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("数据库未返回 cluster_ops 记录 ID");
        }
        return keys.getKey().longValue();
    }

    private long count(String sql, List<Object> arguments) {
        Long value = this.jdbc.queryForObject(sql, Long.class, arguments.toArray());
        return value == null ? 0 : value;
    }

    private Object parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return this.objectMapper.readValue(value, new TypeReference<Object>() {
            });
        }
        catch (JsonProcessingException exception) {
            return Map.of("unreadableJson", true);
        }
    }

    private Map<String, Object> jsonObject(String value) {
        Object parsed = parseJson(value);
        Map<String, Object> result = new LinkedHashMap<>();
        if (parsed instanceof Map<?, ?> map) {
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
        }
        return result;
    }

    private String json(Object value) {
        try {
            return this.objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("cluster_ops JSON 序列化失败", exception);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(this.clock);
    }

    private Long currentUserId() {
        return AuthContext.current().id();
    }

    private static int lookbackHours(Integer value) {
        int hours = value == null ? 24 : value;
        if (hours < 1 || hours > 168) {
            throw ApiException.badRequest("分析窗口必须在 1 到 168 小时之间");
        }
        return hours;
    }

    private static String scheduledInspectionId(long clusterId, LocalDateTime due) {
        return UUID.nameUUIDFromBytes(("cluster-inspection:" + clusterId + ":" + due).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    private static String safePrometheusError(RuntimeException exception) {
        if (exception instanceof PrometheusClient.PrometheusException safe) {
            return safe.getMessage();
        }
        return "Prometheus 暂不可用，请检查网络、地址和只读凭据";
    }

    private static boolean isDemo(String tags) {
        return tags != null && tags.toUpperCase(Locale.ROOT).contains("DEMO");
    }

    private static double round(double value) {
        return Math.round(value * 10d) / 10d;
    }

    private static String enumText(String value, int max, String label) {
        String normalized = required(value, max, label).toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z][A-Z0-9_]*")) {
            throw ApiException.badRequest(label + "格式无效");
        }
        return normalized;
    }

    private static String required(String value, int max, String label) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest(label + "不能为空");
        }
        return optional(value, max, label);
    }

    private static String optional(String value, int max, String label) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw ApiException.badRequest(label + "长度不能超过 " + max + " 个字符");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }

    private static Timestamp timestamp(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static final class Filter {
        private final StringBuilder where = new StringBuilder();

        private final List<Object> arguments = new ArrayList<>();
    }

    private record ClusterRef(long id, String name, String type, String environment, String status, String tags) {
    }

    private record NodeInfo(long id, String hostname, Integer cpuCores) {
    }

    private record StoredSource(long id, long clusterId, String sourceType, String endpointUrl, String username,
            String passwordSecret, boolean enabled, LocalDateTime createdAt) {
    }

    private record DiagnosisRecord(long id, long clusterId, String status, String evidenceJson) {
    }

    private record ScheduleRecord(long clusterId, boolean enabled, int intervalHours, LocalDateTime nextRunAt,
            LocalDateTime updatedAt) {
    }

    private record CollectionPersistence(int sampleCount, int alertsCreated, List<MetricView> samples) {
        private CollectionPersistence {
            samples = List.copyOf(samples);
        }
    }

    private record InspectionContent(String id, long clusterId, String status, String content, String clusterName,
            String tags) {
    }

    private record MetricSnapshot(LocalDateTime from, LocalDateTime to, List<MetricView> all, List<MetricView> latest,
            boolean truncated) {
    }

    public record MetricInput(Long nodeId, String serviceName, String metricName, Double value, String unit,
            LocalDateTime recordedAt) {
    }

    public record MetricView(long id, long clusterId, Long nodeId, String nodeName, String serviceName,
            String metricName, double value, String unit, String source, LocalDateTime recordedAt) {
    }

    public record IngestionResult(String status, int persistedSamples, int alertsCreated, String source,
            LocalDateTime ingestedAt) {
    }

    public record CollectionResult(String status, boolean success, String message, int queryCount, int remoteSamples,
            int persistedSamples, int alertsCreated, LocalDateTime collectedAt, boolean realRemoteResponse,
            List<MetricView> samples) {
        public CollectionResult {
            samples = List.copyOf(samples);
        }
    }

    public record AlertView(long id, long clusterId, String severity, String status, String title, String detail,
            String metricName, Double actualValue, Double thresholdValue, LocalDateTime createdAt, Long acknowledgedBy,
            LocalDateTime acknowledgedAt) {
    }

    public record DiagnosisView(long id, long clusterId, String severity, String title, Object evidence,
            String recommendation, String status, Long createdBy, LocalDateTime createdAt) {
        public boolean changesApplied() {
            return false;
        }
    }

    public record DiagnosisResult(String status, long clusterId, LocalDateTime windowStart, LocalDateTime windowEnd,
            int metricSamples, boolean truncated, boolean rootCauseConfirmed, List<DiagnosisView> findings) {
        public DiagnosisResult {
            findings = List.copyOf(findings);
        }
    }

    public record SourceInput(long clusterId, String sourceType, String endpointUrl, String username,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String password, Boolean enabled) {
        @Override
        public String toString() {
            return "SourceInput[clusterId=" + this.clusterId + ", sourceType=" + this.sourceType + ", password=***]";
        }
    }

    public record SourceView(long id, long clusterId, String sourceType, String endpointUrl, String username,
            boolean secretConfigured, boolean enabled, LocalDateTime createdAt) {
    }

    public record ScheduleInput(Boolean enabled, Integer intervalHours) {
    }

    public record ScheduleView(long clusterId, boolean enabled, int intervalHours, LocalDateTime nextRunAt,
            LocalDateTime updatedAt) {
    }

    public record ScheduledInspection(long clusterId, int intervalHours, LocalDateTime nextRunAt) {
    }

    public record ClusterSummary(long id, String name, String clusterType, String environment, String status,
            boolean demo, long nodeCount, long serviceCount, long activeAlerts, LocalDateTime latestMetricAt,
            boolean monitoringConfigured, Double latestInspectionScore, boolean scheduleEnabled) {
    }

    public record Overview(long totalClusters, long monitoredClusters, long metricSamples24h, long activeAlerts,
            long criticalAlerts, long openRecommendations, List<ClusterSummary> clusters) {
        public Overview {
            clusters = List.copyOf(clusters);
        }
    }

    public record InspectionView(String id, long clusterId, String status, Double score, Object summary, Long createdBy,
            LocalDateTime createdAt, LocalDateTime completedAt) {
        public String format() {
            return "HTML";
        }

        public String downloadUrl() {
            return "/api/cluster-ops/inspections/" + this.id + "/download";
        }
    }

    public record DownloadContent(String filename, byte[] content) {
    }

    public record ReportData(int schemaVersion, boolean demo, ClusterInfo cluster, LocalDateTime windowStart,
            LocalDateTime windowEnd, LocalDateTime generatedAt, String triggerType, LocalDateTime scheduledFor,
            AvailabilityInfo availability, List<MetricView> capacity, HealthInfo health, List<AlertView> activeAlerts,
            List<Finding> findings, List<Map<String, Object>> recommendations, EvidenceInfo evidence,
            List<String> limitations) {
    }

    public record ClusterInfo(long id, String name, String clusterType, String environment, String status, boolean demo) {
    }

    public record NodeStatus(long id, String hostname, String status, Integer cpuCores) {
    }

    public record ServiceStatus(String serviceName, String serviceType, String status) {
    }

    public record AvailabilityInfo(List<NodeStatus> nodes, List<ServiceStatus> services,
            List<MetricView> availabilityMetrics, Double metricAvailabilityPercent, Double snapshotAvailabilityPercent) {
    }

    public record HealthInfo(Double score, String status, Map<String, Object> scorePenalties) {
    }

    public record EvidenceInfo(int metricSampleCount, int latestMetricCount, boolean truncated, List<Long> metricIds,
            List<String> sources, Map<String, Object> thresholds, boolean storedMetricsOnly, boolean rootCauseConfirmed,
            String analysisMode) {
    }

}
