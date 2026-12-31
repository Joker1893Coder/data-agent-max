/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.cluster;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Cluster configuration, local snapshots and audit-only dry-run operations. */
@Service
public class ClusterService {

    private static final int LEGACY_LIMIT = 200;

    private static final String CLUSTER_SELECT = "SELECT id,name,cluster_type,version,description,management_url,"
            + "management_username,management_password_secret,owner,environment,status,last_check_status,"
            + "last_check_message,last_check_at,tags,created_at,updated_at FROM bigdata_cluster ";

    private static final RowMapper<StoredCluster> CLUSTER_MAPPER = (result, rowNum) -> new StoredCluster(
            result.getLong("id"), result.getString("name"), result.getString("cluster_type"),
            result.getString("version"), result.getString("description"), result.getString("management_url"),
            result.getString("management_username"), result.getString("management_password_secret"),
            result.getString("owner"), result.getString("environment"), result.getString("status"),
            result.getString("last_check_status"), result.getString("last_check_message"),
            dateTime(result, "last_check_at"), result.getString("tags"), dateTime(result, "created_at"),
            dateTime(result, "updated_at"));

    private final JdbcTemplate jdbc;

    private final SecretCipher cipher;

    private final ClusterManagerClient manager;

    private final TransactionTemplate transactions;

    private final RowMapper<ClusterView> clusterMapper = (result, rowNum) -> toView(CLUSTER_MAPPER.mapRow(result, rowNum));

    private final RowMapper<NodeView> nodeMapper = (result, rowNum) -> new NodeView(result.getLong("id"),
            result.getLong("cluster_id"), result.getString("hostname"), result.getString("roles"),
            result.getString("status"), (Integer) result.getObject("cpu_cores"), result.getBigDecimal("memory_gb"),
            result.getBigDecimal("disk_gb"), result.getString("rack"), result.getString("agent_version"),
            dateTime(result, "last_heartbeat_at"), result.getBoolean("enabled"));

    private final RowMapper<ServiceView> serviceMapper = (result, rowNum) -> new ServiceView(result.getLong("id"),
            result.getLong("cluster_id"), result.getString("service_name"), result.getString("service_type"),
            result.getString("status"), result.getString("version"), result.getBoolean("ha_enabled"),
            result.getString("config_json"), dateTime(result, "last_check_at"));

    private final RowMapper<OperationView> operationMapper = (result, rowNum) -> new OperationView(result.getLong("id"),
            result.getLong("cluster_id"), result.getString("operation_type"), result.getString("target"),
            result.getString("status"), result.getBoolean("dry_run"), (Long) result.getObject("operator_id"),
            result.getString("detail"), dateTime(result, "started_at"), dateTime(result, "finished_at"));

    public ClusterService(JdbcTemplate jdbc, SecretCipher cipher, ClusterManagerClient manager,
            TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.manager = manager;
        this.transactions = transactions;
    }

    public List<ClusterView> clusters(String query) {
        return clusters(query, null, null);
    }

    public List<ClusterView> clusters(String query, String environment, String status) {
        ClusterFilter filter = new ClusterFilter(query, environment, status);
        return jdbc.query(CLUSTER_SELECT + filter.where() + "ORDER BY id LIMIT " + LEGACY_LIMIT, clusterMapper,
                filter.arguments().toArray());
    }

    public PageResponse<ClusterView> clusters(String query, PageRequest request) {
        return clusters(query, null, null, request);
    }

    public PageResponse<ClusterView> clusters(String query, String environment, String status, PageRequest request) {
        ClusterFilter filter = new ClusterFilter(query, environment, status);
        long total = count("SELECT COUNT(*) FROM bigdata_cluster " + filter.where(), filter.arguments());
        List<ClusterView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(filter.arguments());
            arguments.add(request.size());
            arguments.add(request.offset());
            items = jdbc.query(CLUSTER_SELECT + filter.where() + "ORDER BY id LIMIT ? OFFSET ?", clusterMapper,
                    arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    public ClusterView get(long id) {
        return toView(findStored(id));
    }

    @Transactional
    public ClusterView create(ClusterInput input) {
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String managementUrl = ClusterManagerClient.normalizeManagementUrl(input.managementUrl());
        String password = managementUrl == null ? null : encrypt(input.managementPassword());
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement statement = connection.prepareStatement("INSERT INTO bigdata_cluster(name,cluster_type,"
                        + "version,description,management_url,management_username,management_password_secret,owner,"
                        + "environment,status,tags) VALUES(?,?,?,?,?,?,?,?,?,'UNKNOWN',?)", new String[] { "id" });
                statement.setString(1, required(input.name(), 120, "集群名称"));
                statement.setString(2, required(input.clusterType(), 40, "集群类型"));
                statement.setString(3, optional(input.version(), 80, "版本"));
                statement.setString(4, optional(input.description(), 1000, "描述"));
                statement.setString(5, managementUrl);
                statement.setString(6, managementUrl == null ? null : username(input.managementUsername()));
                statement.setString(7, password);
                statement.setString(8, required(input.owner(), 120, "负责人"));
                statement.setString(9, environment(input.environment()));
                statement.setString(10, optional(input.tags(), 1000, "标签"));
                return statement;
            }, keys);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("集群名称已存在");
        }
        if (keys.getKey() == null) {
            throw new IllegalStateException("数据库未返回集群 ID");
        }
        return get(keys.getKey().longValue());
    }

    @Transactional
    public ClusterView update(long id, ClusterInput input) {
        StoredCluster existing = findStored(id);
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String managementUrl = input.managementUrl() == null ? existing.managementUrl()
                : ClusterManagerClient.normalizeManagementUrl(input.managementUrl());
        String username = input.managementUsername() == null ? existing.managementUsername()
                : username(input.managementUsername());
        String secret = existing.managementPasswordSecret();
        if (input.managementPassword() != null && !input.managementPassword().isBlank()) {
            secret = encrypt(input.managementPassword());
        }
        if (managementUrl == null) {
            username = null;
            secret = null;
        }
        try {
            jdbc.update("UPDATE bigdata_cluster SET name=?,cluster_type=?,version=?,description=?,management_url=?,"
                    + "management_username=?,management_password_secret=?,owner=?,environment=?,tags=?,"
                    + "updated_at=CURRENT_TIMESTAMP WHERE id=?", required(input.name(), 120, "集群名称"),
                    required(input.clusterType(), 40, "集群类型"), optional(input.version(), 80, "版本"),
                    optional(input.description(), 1000, "描述"), managementUrl, username, secret,
                    required(input.owner(), 120, "负责人"), environment(input.environment()),
                    optional(input.tags(), 1000, "标签"), id);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("集群名称已存在");
        }
        return get(id);
    }

    @Transactional
    public void delete(long id) {
        findStored(id);
        jdbc.update("DELETE FROM cluster_inspection_schedule WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_inspection WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_diagnosis WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_alert WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_metric WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_monitor_source WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_operation WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_node WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM cluster_service WHERE cluster_id=?", id);
        jdbc.update("DELETE FROM bigdata_cluster WHERE id=?", id);
    }

    public List<NodeView> nodes(long clusterId) {
        findStored(clusterId);
        return jdbc.query(nodeSelect() + "WHERE cluster_id=? ORDER BY id LIMIT " + LEGACY_LIMIT, nodeMapper, clusterId);
    }

    public PageResponse<NodeView> nodes(long clusterId, PageRequest request) {
        findStored(clusterId);
        long total = count("SELECT COUNT(*) FROM cluster_node WHERE cluster_id=?", List.of(clusterId));
        List<NodeView> items = List.of();
        if (request.offset() < total) {
            items = jdbc.query(nodeSelect() + "WHERE cluster_id=? ORDER BY id LIMIT ? OFFSET ?", nodeMapper, clusterId,
                    request.size(), request.offset());
        }
        return PageResponse.of(items, request, total);
    }

    public List<ServiceView> services(long clusterId) {
        findStored(clusterId);
        return jdbc.query(serviceSelect() + "WHERE cluster_id=? ORDER BY id LIMIT " + LEGACY_LIMIT, serviceMapper,
                clusterId);
    }

    public PageResponse<ServiceView> services(long clusterId, PageRequest request) {
        findStored(clusterId);
        long total = count("SELECT COUNT(*) FROM cluster_service WHERE cluster_id=?", List.of(clusterId));
        List<ServiceView> items = List.of();
        if (request.offset() < total) {
            items = jdbc.query(serviceSelect() + "WHERE cluster_id=? ORDER BY id LIMIT ? OFFSET ?", serviceMapper,
                    clusterId, request.size(), request.offset());
        }
        return PageResponse.of(items, request, total);
    }

    public List<OperationView> operations(long clusterId) {
        findStored(clusterId);
        return jdbc.query(operationSelect() + "WHERE cluster_id=? ORDER BY id DESC LIMIT " + LEGACY_LIMIT,
                operationMapper, clusterId);
    }

    public PageResponse<OperationView> operations(long clusterId, PageRequest request) {
        findStored(clusterId);
        long total = count("SELECT COUNT(*) FROM cluster_operation WHERE cluster_id=?", List.of(clusterId));
        List<OperationView> items = List.of();
        if (request.offset() < total) {
            items = jdbc.query(operationSelect() + "WHERE cluster_id=? ORDER BY id DESC LIMIT ? OFFSET ?",
                    operationMapper, clusterId, request.size(), request.offset());
        }
        return PageResponse.of(items, request, total);
    }

    public ConnectionTestResult test(long clusterId) {
        long started = System.nanoTime();
        StoredCluster cluster = findStored(clusterId);
        ClusterManagerClient.Connection connection;
        try {
            connection = connection(cluster);
        }
        catch (RuntimeException exception) {
            return persistTest(cluster, "UNAVAILABLE", "管理凭据不可用，请由管理员重新保存", started);
        }
        if (connection == null) {
            return persistTest(cluster, "CONFIG_REQUIRED", "未完整配置管理地址、账号和密码，未发起网络请求", started);
        }
        try {
            ClusterManagerClient.ConnectionCheck check = manager.test(connection);
            return persistTest(cluster, "OK", check.message(), started);
        }
        catch (RuntimeException exception) {
            return persistTest(cluster, "UNAVAILABLE", safeMessage(exception), started);
        }
    }

    /** A failed remote read only updates check metadata; the old node/service snapshot remains intact. */
    public SyncResult sync(long clusterId) {
        StoredCluster cluster = findStored(clusterId);
        ClusterManagerClient.Connection connection;
        try {
            connection = connection(cluster);
        }
        catch (RuntimeException exception) {
            return syncFailure(cluster, "UNAVAILABLE", "管理凭据不可用，请由管理员重新保存");
        }
        if (connection == null) {
            return syncFailure(cluster, "CONFIG_REQUIRED", "未完整配置管理地址、账号和密码，未发起网络请求");
        }
        ClusterManagerClient.ClusterSnapshot snapshot;
        try {
            snapshot = manager.fetchSnapshot(connection, cluster.name());
        }
        catch (RuntimeException exception) {
            return syncFailure(cluster, "UNAVAILABLE", safeMessage(exception));
        }
        SyncResult result = transactions.execute(status -> replaceSnapshot(clusterId, snapshot));
        if (result == null) {
            throw new IllegalStateException("集群同步事务未返回结果");
        }
        return result;
    }

    /** This application intentionally has no real start/stop/restart executor. */
    @Transactional
    public OperationView dryRun(long clusterId, String operationType, Long operatorId) {
        StoredCluster cluster = findStored(clusterId);
        String normalized = operationType == null ? "" : operationType.toUpperCase(Locale.ROOT);
        if (!List.of("START", "STOP", "RESTART").contains(normalized)) {
            throw ApiException.badRequest("仅支持 START、STOP、RESTART dry-run");
        }
        String detail = "SIMULATED DRY RUN：仅记录操作意图，未调用 Cloudera Manager 状态变更 API，未改变任何真实集群状态";
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("INSERT INTO cluster_operation(cluster_id,"
                    + "operation_type,target,status,dry_run,operator_id,detail,started_at,finished_at) "
                    + "VALUES(?,?,?,'DRY_RUN',TRUE,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", new String[] { "id" });
            statement.setLong(1, clusterId);
            statement.setString(2, normalized);
            statement.setString(3, cluster.name());
            if (operatorId == null) {
                statement.setNull(4, java.sql.Types.BIGINT);
            }
            else {
                statement.setLong(4, operatorId);
            }
            statement.setString(5, detail);
            return statement;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("数据库未返回操作 ID");
        }
        return jdbc.queryForObject(operationSelect() + "WHERE id=?", operationMapper, keys.getKey().longValue());
    }

    private SyncResult replaceSnapshot(long clusterId, ClusterManagerClient.ClusterSnapshot snapshot) {
        jdbc.queryForObject("SELECT id FROM bigdata_cluster WHERE id=? FOR UPDATE", Long.class, clusterId);
        Map<String, Long> nodeIds = jdbc.query("SELECT id,hostname FROM cluster_node WHERE cluster_id=?",
                result -> {
                    Map<String, Long> values = new HashMap<>();
                    while (result.next()) {
                        values.put(result.getString("hostname"), result.getLong("id"));
                    }
                    return values;
                }, clusterId);
        LocalDateTime checkedAt = LocalDateTime.now();
        for (ClusterManagerClient.NodeSnapshot node : snapshot.nodes()) {
            Long existing = nodeIds.get(node.hostname());
            if (existing == null) {
                jdbc.update("INSERT INTO cluster_node(cluster_id,hostname,roles,status,cpu_cores,memory_gb,disk_gb,rack,"
                        + "agent_version,last_heartbeat_at,enabled) VALUES(?,?,?,?,?,?,?,?,?,?,?)", clusterId,
                        node.hostname(), node.roles(), node.status(), node.cpuCores(), node.memoryGb(), node.diskGb(),
                        node.rack(), node.agentVersion(), node.lastHeartbeatAt(), node.enabled());
            }
            else {
                jdbc.update("UPDATE cluster_node SET roles=?,status=?,cpu_cores=?,memory_gb=?,disk_gb=?,rack=?,"
                        + "agent_version=?,last_heartbeat_at=?,enabled=? WHERE id=?", node.roles(), node.status(),
                        node.cpuCores(), node.memoryGb(), node.diskGb(), node.rack(), node.agentVersion(),
                        node.lastHeartbeatAt(), node.enabled(), existing);
            }
        }
        deleteRemoved("cluster_node", "hostname", clusterId,
                snapshot.nodes().stream().map(ClusterManagerClient.NodeSnapshot::hostname).toList());

        Map<String, Long> serviceIds = jdbc.query("SELECT id,service_name FROM cluster_service WHERE cluster_id=?",
                result -> {
                    Map<String, Long> values = new HashMap<>();
                    while (result.next()) {
                        values.put(result.getString("service_name"), result.getLong("id"));
                    }
                    return values;
                }, clusterId);
        for (ClusterManagerClient.ServiceSnapshot service : snapshot.services()) {
            Long existing = serviceIds.get(service.serviceName());
            if (existing == null) {
                jdbc.update("INSERT INTO cluster_service(cluster_id,service_name,service_type,status,version,ha_enabled,"
                        + "config_json,last_check_at) VALUES(?,?,?,?,?,?,?,?)", clusterId, service.serviceName(),
                        service.serviceType(), service.status(), service.version(), service.haEnabled(),
                        service.configJson(), checkedAt);
            }
            else {
                jdbc.update("UPDATE cluster_service SET service_type=?,status=?,version=?,ha_enabled=?,config_json=?,"
                        + "last_check_at=? WHERE id=?", service.serviceType(), service.status(), service.version(),
                        service.haEnabled(), service.configJson(), checkedAt, existing);
            }
        }
        deleteRemoved("cluster_service", "service_name", clusterId,
                snapshot.services().stream().map(ClusterManagerClient.ServiceSnapshot::serviceName).toList());
        String message = "Cloudera Manager API v19 真实同步完成；节点 " + snapshot.nodes().size() + "，服务 "
                + snapshot.services().size();
        jdbc.update("UPDATE bigdata_cluster SET status='AVAILABLE',last_check_status='OK',last_check_message=?,"
                + "last_check_at=CURRENT_TIMESTAMP WHERE id=?", message, clusterId);
        return new SyncResult("OK", message, snapshot.nodes().size(), snapshot.services().size(), checkedAt);
    }

    private void deleteRemoved(String table, String keyColumn, long clusterId, List<String> retained) {
        if (retained.isEmpty()) {
            jdbc.update("DELETE FROM " + table + " WHERE cluster_id=?", clusterId);
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(retained.size(), "?"));
        List<Object> arguments = new ArrayList<>();
        arguments.add(clusterId);
        arguments.addAll(retained);
        jdbc.update("DELETE FROM " + table + " WHERE cluster_id=? AND " + keyColumn + " NOT IN (" + placeholders + ")",
                arguments.toArray());
    }

    private ConnectionTestResult persistTest(StoredCluster cluster, String status, String message, long started) {
        persistCheck(cluster.id(), status, message);
        long duration = (System.nanoTime() - started) / 1_000_000;
        return new ConnectionTestResult(status, "OK".equals(status), message, duration, isDemo(cluster));
    }

    private SyncResult syncFailure(StoredCluster cluster, String status, String message) {
        persistCheck(cluster.id(), status, message);
        int nodes = (int) count("SELECT COUNT(*) FROM cluster_node WHERE cluster_id=?", List.of(cluster.id()));
        int services = (int) count("SELECT COUNT(*) FROM cluster_service WHERE cluster_id=?", List.of(cluster.id()));
        return new SyncResult(status, message + "；旧快照保持不变", nodes, services, null);
    }

    private void persistCheck(long clusterId, String status, String message) {
        String clusterStatus = switch (status) {
            case "OK" -> "AVAILABLE";
            case "UNAVAILABLE" -> "UNAVAILABLE";
            default -> null;
        };
        if (clusterStatus == null) {
            jdbc.update("UPDATE bigdata_cluster SET last_check_status=?,last_check_message=?,"
                    + "last_check_at=CURRENT_TIMESTAMP WHERE id=?", status, message, clusterId);
        }
        else {
            jdbc.update("UPDATE bigdata_cluster SET status=?,last_check_status=?,last_check_message=?,"
                    + "last_check_at=CURRENT_TIMESTAMP WHERE id=?", clusterStatus, status, message, clusterId);
        }
    }

    private ClusterManagerClient.Connection connection(StoredCluster cluster) {
        if (cluster.managementUrl() == null || cluster.managementUrl().isBlank() || cluster.managementUsername() == null
                || cluster.managementUsername().isBlank() || cluster.managementPasswordSecret() == null
                || cluster.managementPasswordSecret().isBlank()) {
            return null;
        }
        return new ClusterManagerClient.Connection(ClusterManagerClient.normalizeManagementUrl(cluster.managementUrl()),
                cluster.managementUsername(), cipher.decrypt(cluster.managementPasswordSecret()));
    }

    private StoredCluster findStored(long id) {
        return jdbc.query(CLUSTER_SELECT + "WHERE id=?", CLUSTER_MAPPER, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("集群不存在: " + id));
    }

    private ClusterView toView(StoredCluster stored) {
        return new ClusterView(stored.id(), stored.name(), stored.clusterType(), stored.version(), stored.description(),
                stored.managementUrl(), stored.managementUsername(), stored.owner(), stored.environment(), stored.status(),
                stored.lastCheckStatus(), stored.lastCheckMessage(), stored.lastCheckAt(), stored.tags(), stored.createdAt(),
                stored.updatedAt());
    }

    private String encrypt(String password) {
        if (password == null || password.isBlank()) {
            return null;
        }
        if (password.length() > 512) {
            throw ApiException.badRequest("管理密码长度不能超过 512 个字符");
        }
        return cipher.encrypt(password);
    }

    private long count(String sql, List<Object> arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments.toArray());
        return value == null ? 0 : value;
    }

    private static String nodeSelect() {
        return "SELECT id,cluster_id,hostname,roles,status,cpu_cores,memory_gb,disk_gb,rack,agent_version,"
                + "last_heartbeat_at,enabled FROM cluster_node ";
    }

    private static String serviceSelect() {
        return "SELECT id,cluster_id,service_name,service_type,status,version,ha_enabled,config_json,last_check_at "
                + "FROM cluster_service ";
    }

    private static String operationSelect() {
        return "SELECT id,cluster_id,operation_type,target,status,dry_run,operator_id,detail,started_at,finished_at "
                + "FROM cluster_operation ";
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

    private static String username(String value) {
        String username = optional(value, 120, "管理账号");
        if (username != null && (username.contains(":") || username.chars().anyMatch(Character::isISOControl))) {
            throw ApiException.badRequest("管理账号不能包含冒号或控制字符");
        }
        return username;
    }

    private static String environment(String value) {
        String environment = optional(value == null || value.isBlank() ? "DEV" : value, 30, "环境");
        return environment.toUpperCase(Locale.ROOT);
    }

    private static boolean isDemo(StoredCluster cluster) {
        return cluster.tags() != null && cluster.tags().toUpperCase(Locale.ROOT).contains("DEMO");
    }

    private static String safeMessage(RuntimeException exception) {
        if (exception instanceof ClusterManagerClient.ClusterManagerException safe) {
            return safe.getMessage();
        }
        return "Cloudera Manager 暂不可用，请检查网络、地址和凭据";
    }

    private static LocalDateTime dateTime(ResultSet result, String column) throws SQLException {
        return result.getTimestamp(column) == null ? null : result.getTimestamp(column).toLocalDateTime();
    }

    private record ClusterFilter(String where, List<Object> arguments) {
        private ClusterFilter(String query, String environment, String status) {
            this(buildWhere(query, environment, status), buildArguments(query, environment, status));
        }

        private static String buildWhere(String query, String environment, String status) {
            StringBuilder where = new StringBuilder("WHERE 1=1 ");
            if (query != null && !query.isBlank()) {
                where.append("AND (LOWER(name) LIKE ? OR LOWER(owner) LIKE ? OR LOWER(environment) LIKE ? "
                        + "OR LOWER(tags) LIKE ?) ");
            }
            if (environment != null && !environment.isBlank()) {
                where.append("AND environment=? ");
            }
            if (status != null && !status.isBlank()) {
                where.append("AND status=? ");
            }
            return where.toString();
        }

        private static List<Object> buildArguments(String query, String environment, String status) {
            List<Object> arguments = new ArrayList<>();
            if (query != null && !query.isBlank()) {
                String keyword = optional(query, 100, "搜索关键字").toLowerCase(Locale.ROOT);
                arguments.addAll(Collections.nCopies(4, "%" + keyword + "%"));
            }
            if (environment != null && !environment.isBlank()) {
                arguments.add(optional(environment, 30, "环境"));
            }
            if (status != null && !status.isBlank()) {
                arguments.add(optional(status, 30, "状态"));
            }
            return arguments;
        }
    }

    private record StoredCluster(long id, String name, String clusterType, String version, String description,
            String managementUrl, String managementUsername, String managementPasswordSecret, String owner,
            String environment, String status, String lastCheckStatus, String lastCheckMessage,
            LocalDateTime lastCheckAt, String tags, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record ClusterInput(String name, String clusterType, String version, String description, String managementUrl,
            String managementUsername, String managementPassword, String owner, String environment, String tags) {
        @Override
        public String toString() {
            return "ClusterInput[name=" + name + ", clusterType=" + clusterType + ", managementPassword=***]";
        }
    }

    public record ClusterView(long id, String name, String clusterType, String version, String description,
            String managementUrl, String managementUsername, String owner, String environment, String status,
            String lastCheckStatus, String lastCheckMessage, LocalDateTime lastCheckAt, String tags,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record NodeView(long id, long clusterId, String hostname, String roles, String status, Integer cpuCores,
            BigDecimal memoryGb, BigDecimal diskGb, String rack, String agentVersion, LocalDateTime lastHeartbeatAt,
            boolean enabled) {
    }

    public record ServiceView(long id, long clusterId, String serviceName, String serviceType, String status,
            String version, boolean haEnabled, String configJson, LocalDateTime lastCheckAt) {
    }

    public record OperationView(long id, long clusterId, String operationType, String target, String status,
            boolean dryRun, Long operatorId, String detail, LocalDateTime startedAt, LocalDateTime finishedAt) {
        public boolean simulated() {
            return dryRun;
        }

        public boolean realStateChanged() {
            return false;
        }
    }

    public record ConnectionTestResult(String status, boolean success, String message, long durationMs, boolean demo) {
    }

    public record SyncResult(String status, String message, int nodes, int services, LocalDateTime syncedAt) {
    }

}
