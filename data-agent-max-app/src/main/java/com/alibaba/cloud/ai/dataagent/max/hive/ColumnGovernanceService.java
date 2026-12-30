/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Physical Hive columns, human governance policies and manual column-level lineage. */
@Service
public class ColumnGovernanceService {

    private static final int MAX_GRAPH_EDGES = 5000;

    private static final int MAX_IMPACT_DEPTH = 12;

    private static final int MAX_IMPACT_NODES = 200;

    private static final int MAX_IMPACT_PATHS = 100;

    private static final Set<String> SENSITIVITIES = Set.of("PUBLIC", "INTERNAL", "SENSITIVE", "RESTRICTED");

    private static final Set<String> REVIEW_STATUSES = Set.of("DRAFT", "PENDING", "IN_REVIEW", "APPROVED",
            "REJECTED");

    private static final String POLICY_SELECT = "SELECT id,datasource_id,database_name,table_name,column_name,"
            + "description,sensitivity,term_code,owner,review_status,quality_score,tags,updated_by,updated_at "
            + "FROM hive_column_policy ";

    private static final String EDGE_SELECT = "SELECT id,datasource_id,source_database,source_table,source_column,"
            + "target_database,target_table,target_column,expression,transform_type,created_by,created_at "
            + "FROM hive_column_lineage ";

    private static final RowMapper<StoredPolicy> POLICY_MAPPER = ColumnGovernanceService::mapPolicy;

    private static final RowMapper<ColumnLineageEdgeView> EDGE_MAPPER = ColumnGovernanceService::mapEdge;

    private final JdbcTemplate jdbc;

    private final HiveService hive;

    private final ObjectMapper objectMapper;

    public ColumnGovernanceService(JdbcTemplate jdbc, HiveService hive, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.hive = hive;
        this.objectMapper = objectMapper;
    }

    /** Return every physical column, including columns which have no persisted policy yet. */
    public List<ColumnView> columns(long tableId) {
        HiveService.HiveTableView table = hive.table(tableId);
        List<StoredPolicy> stored = jdbc.query(POLICY_SELECT + "WHERE datasource_id=? AND database_name=? "
                + "AND table_name=? ORDER BY column_name", POLICY_MAPPER, table.datasourceId(), table.databaseName(),
                table.tableName());
        Map<String, StoredPolicy> policies = new HashMap<>();
        for (StoredPolicy policy : stored) {
            policies.put(normalize(policy.columnName()), policy);
        }
        return table.columns().stream().map(column -> merge(table, column, policies.get(normalize(column.name()))))
                .toList();
    }

    /** Upsert exactly one policy after resolving the path variable to a real physical column. */
    @Transactional
    public ColumnView upsertPolicy(long tableId, String columnName, ColumnPolicyCommand command) {
        HiveService.HiveTableView table = hive.table(tableId);
        HiveMetadata.Column physical = requirePhysicalColumn(table.columns(), columnName);
        ValidatedPolicy validated = validate(command);
        jdbc.queryForObject("SELECT id FROM hive_table_asset WHERE id=? FOR UPDATE", Long.class, tableId);
        List<StoredPolicy> existing = jdbc.query(POLICY_SELECT + "WHERE datasource_id=? AND database_name=? "
                + "AND table_name=? AND LOWER(column_name)=LOWER(?)", POLICY_MAPPER, table.datasourceId(),
                table.databaseName(), table.tableName(), physical.name());
        Long userId = AuthContext.find().map(CurrentUser::id).orElse(null);
        if (existing.isEmpty()) {
            jdbc.update("INSERT INTO hive_column_policy(datasource_id,database_name,table_name,column_name,"
                    + "description,sensitivity,term_code,owner,review_status,quality_score,tags,updated_by,updated_at) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)", table.datasourceId(), table.databaseName(),
                    table.tableName(), physical.name(), validated.description(), validated.sensitivity(),
                    validated.termCode(), validated.owner(), validated.reviewStatus(), validated.qualityScore(),
                    validated.tags(), userId);
        }
        else {
            jdbc.update("UPDATE hive_column_policy SET column_name=?,description=?,sensitivity=?,term_code=?,owner=?,"
                    + "review_status=?,quality_score=?,tags=?,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    physical.name(), validated.description(), validated.sensitivity(), validated.termCode(),
                    validated.owner(), validated.reviewStatus(), validated.qualityScore(), validated.tags(), userId,
                    existing.get(0).id());
        }
        String canonicalName = physical.name();
        return columns(tableId).stream().filter(column -> column.columnName().equals(canonicalName)).findFirst()
                .orElseThrow(() -> new IllegalStateException("列策略写入后无法读取物理列: " + canonicalName));
    }

    @Transactional
    public ColumnLineageEdgeView create(ColumnLineageCommand command) {
        ValidatedLineage candidate = validate(command);
        requireHiveDatasource(candidate.datasourceId());
        lockDatasource(candidate.datasourceId());
        candidate = resolvePhysicalColumns(candidate);
        requireNoDuplicate(candidate, null);
        if (wouldCreateCycle(candidate, null)) {
            throw ApiException.badRequest("列血缘边会形成有向环，已拒绝写入");
        }
        Long userId = AuthContext.find().map(CurrentUser::id).orElse(null);
        jdbc.update("INSERT INTO hive_column_lineage(datasource_id,source_database,source_table,source_column,"
                + "target_database,target_table,target_column,expression,transform_type,created_by) "
                + "VALUES(?,?,?,?,?,?,?,?,?,?)", candidate.datasourceId(), candidate.sourceDatabase(),
                candidate.sourceTable(), candidate.sourceColumn(), candidate.targetDatabase(), candidate.targetTable(),
                candidate.targetColumn(), candidate.expression(), candidate.transformType(), userId);
        return jdbc.query(EDGE_SELECT + "WHERE datasource_id=? AND source_database=? AND source_table=? "
                + "AND source_column=? AND target_database=? AND target_table=? AND target_column=? "
                + "AND transform_type=?", EDGE_MAPPER, candidate.datasourceId(), candidate.sourceDatabase(),
                candidate.sourceTable(), candidate.sourceColumn(), candidate.targetDatabase(), candidate.targetTable(),
                candidate.targetColumn(), candidate.transformType()).get(0);
    }

    @Transactional
    public ColumnLineageEdgeView update(long edgeId, ColumnLineageCommand command) {
        ColumnLineageEdgeView existing = edge(edgeId);
        ValidatedLineage candidate = validate(command);
        requireHiveDatasource(candidate.datasourceId());
        lockDatasource(existing.datasourceId());
        if (existing.datasourceId() != candidate.datasourceId()) {
            lockDatasource(candidate.datasourceId());
        }
        candidate = resolvePhysicalColumns(candidate);
        requireNoDuplicate(candidate, edgeId);
        if (wouldCreateCycle(candidate, edgeId)) {
            throw ApiException.badRequest("列血缘边更新会形成有向环，已拒绝写入");
        }
        jdbc.update("UPDATE hive_column_lineage SET datasource_id=?,source_database=?,source_table=?,source_column=?,"
                + "target_database=?,target_table=?,target_column=?,expression=?,transform_type=? WHERE id=?",
                candidate.datasourceId(), candidate.sourceDatabase(), candidate.sourceTable(), candidate.sourceColumn(),
                candidate.targetDatabase(), candidate.targetTable(), candidate.targetColumn(), candidate.expression(),
                candidate.transformType(), edgeId);
        return edge(edgeId);
    }

    @Transactional
    public void delete(long edgeId) {
        if (jdbc.update("DELETE FROM hive_column_lineage WHERE id=?", edgeId) == 0) {
            throw ApiException.notFound("Hive 列血缘边不存在: " + edgeId);
        }
    }

    public ColumnLineageEdgeView edge(long edgeId) {
        return jdbc.query(EDGE_SELECT + "WHERE id=?", EDGE_MAPPER, edgeId).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Hive 列血缘边不存在: " + edgeId));
    }

    public ColumnLineageGraph graph(Long datasourceId, String tableFilter) {
        if (datasourceId != null) {
            requireHiveDatasource(datasourceId);
        }
        TableFilter filter = TableFilter.parse(tableFilter);
        StringBuilder sql = new StringBuilder(EDGE_SELECT).append("WHERE 1=1 ");
        List<Object> parameters = new ArrayList<>();
        if (datasourceId != null) {
            sql.append("AND datasource_id=? ");
            parameters.add(datasourceId);
        }
        appendTableFilter(sql, parameters, filter);
        sql.append("ORDER BY id LIMIT ").append(MAX_GRAPH_EDGES + 1);
        List<ColumnLineageEdgeView> loaded = jdbc.query(sql.toString(), EDGE_MAPPER, parameters.toArray());
        boolean truncated = loaded.size() > MAX_GRAPH_EDGES;
        List<ColumnLineageEdgeView> edges = truncated ? loaded.subList(0, MAX_GRAPH_EDGES) : loaded;
        return new ColumnLineageGraph(nodesFor(datasourceId, filter, edges), List.copyOf(edges), truncated);
    }

    /** Bounded paths whose nodes and edges always retain column identity. */
    public ColumnLineageImpact impact(long datasourceId, String database, String table, String column,
            HiveLineageService.LineageDirection requestedDirection) {
        requireHiveDatasource(datasourceId);
        String checkedDatabase = HiveJdbcUrlValidator.identifier(database, "数据库", 160);
        String checkedTable = HiveJdbcUrlValidator.identifier(table, "表", 200);
        String checkedColumn = HiveJdbcUrlValidator.identifier(column, "列", 200);
        checkedColumn = requirePhysicalColumn(datasourceId, checkedDatabase, checkedTable, checkedColumn);
        HiveLineageService.LineageDirection direction = requestedDirection == null
                ? HiveLineageService.LineageDirection.DOWNSTREAM : requestedDirection;
        List<ColumnLineageEdgeView> loaded = jdbc.query(EDGE_SELECT + "WHERE datasource_id=? ORDER BY id LIMIT "
                + (MAX_GRAPH_EDGES + 1), EDGE_MAPPER, datasourceId);
        boolean truncated = loaded.size() > MAX_GRAPH_EDGES;
        List<ColumnLineageEdgeView> edges = loaded.stream().limit(MAX_GRAPH_EDGES).toList();
        Map<NodeKey, ColumnNode> assets = assets(datasourceId);
        Map<NodeKey, List<Adjacent>> adjacency = new HashMap<>();
        for (ColumnLineageEdgeView edge : edges) {
            NodeKey source = nodeKey(edge.datasourceId(), edge.sourceDatabase(), edge.sourceTable(), edge.sourceColumn());
            NodeKey target = nodeKey(edge.datasourceId(), edge.targetDatabase(), edge.targetTable(), edge.targetColumn());
            if (direction == HiveLineageService.LineageDirection.DOWNSTREAM) {
                adjacency.computeIfAbsent(source, ignored -> new ArrayList<>()).add(new Adjacent(target, edge));
            }
            else {
                adjacency.computeIfAbsent(target, ignored -> new ArrayList<>()).add(new Adjacent(source, edge));
            }
        }
        adjacency.values().forEach(neighbors -> neighbors.sort(Comparator.comparing(adjacent -> adjacent.node().key())));
        NodeKey root = nodeKey(datasourceId, checkedDatabase, checkedTable, checkedColumn);
        Deque<PathState> queue = new ArrayDeque<>();
        queue.add(new PathState(root, List.of(root)));
        Set<NodeKey> discovered = new LinkedHashSet<>();
        discovered.add(root);
        Map<Long, ColumnLineageEdgeView> traversedEdges = new LinkedHashMap<>();
        List<List<String>> paths = new ArrayList<>();
        while (!queue.isEmpty()) {
            PathState current = queue.removeFirst();
            if (current.path().size() > 1) {
                if (paths.size() >= MAX_IMPACT_PATHS) {
                    truncated = true;
                    continue;
                }
                paths.add(current.path().stream().map(NodeKey::key).toList());
            }
            List<Adjacent> neighbors = adjacency.getOrDefault(current.node(), List.of());
            if (current.path().size() - 1 >= MAX_IMPACT_DEPTH) {
                if (!neighbors.isEmpty()) {
                    truncated = true;
                }
                continue;
            }
            for (Adjacent adjacent : neighbors) {
                traversedEdges.putIfAbsent(adjacent.edge().id(), adjacent.edge());
                if (discovered.contains(adjacent.node())) {
                    continue;
                }
                if (discovered.size() >= MAX_IMPACT_NODES) {
                    truncated = true;
                    break;
                }
                discovered.add(adjacent.node());
                List<NodeKey> path = new ArrayList<>(current.path());
                path.add(adjacent.node());
                queue.addLast(new PathState(adjacent.node(), List.copyOf(path)));
            }
        }
        if (paths.isEmpty()) {
            paths.add(List.of(root.key()));
        }
        List<ColumnNode> nodes = discovered.stream()
                .map(key -> assets.getOrDefault(key, ColumnNode.unknown(datasourceId, key))).toList();
        return new ColumnLineageImpact(root.key(), direction, MAX_IMPACT_DEPTH, truncated, nodes,
                List.copyOf(traversedEdges.values()), List.copyOf(paths));
    }

    private ColumnView merge(HiveService.HiveTableView table, HiveMetadata.Column column, StoredPolicy policy) {
        if (policy == null) {
            return new ColumnView(null, table.id(), table.datasourceId(), table.databaseName(), table.tableName(),
                    column.name(), column.name(), column.type(), column.nullable(), column.comment(), column.ordinal(),
                    column.partition(), column.comment(), "INTERNAL", null, null, "DRAFT", null, null, null, null,
                    false);
        }
        return new ColumnView(policy.id(), table.id(), table.datasourceId(), table.databaseName(), table.tableName(),
                column.name(), column.name(), column.type(), column.nullable(), column.comment(), column.ordinal(),
                column.partition(), policy.description() == null ? column.comment() : policy.description(),
                policy.sensitivity(), policy.termCode(), policy.owner(), policy.reviewStatus(), policy.qualityScore(),
                policy.tags(), policy.updatedBy(), policy.updatedAt(), true);
    }

    private ValidatedPolicy validate(ColumnPolicyCommand command) {
        if (command == null) {
            throw ApiException.badRequest("列策略请求不能为空");
        }
        String description = bounded(command.description(), "description", 2000);
        String sensitivity = command.sensitivity() == null ? "INTERNAL"
                : command.sensitivity().trim().toUpperCase(Locale.ROOT);
        if (!SENSITIVITIES.contains(sensitivity)) {
            throw ApiException.badRequest("sensitivity 仅允许 PUBLIC、INTERNAL、SENSITIVE、RESTRICTED");
        }
        String reviewStatus = command.reviewStatus() == null ? "DRAFT"
                : command.reviewStatus().trim().toUpperCase(Locale.ROOT);
        if (!REVIEW_STATUSES.contains(reviewStatus)) {
            throw ApiException.badRequest("reviewStatus 仅允许 DRAFT、PENDING、IN_REVIEW、APPROVED、REJECTED");
        }
        String termCode = blankToNull(bounded(command.termCode(), "termCode", 80));
        String owner = blankToNull(bounded(command.owner(), "owner", 120));
        String tags = bounded(command.tags(), "tags", 1000);
        BigDecimal qualityScore = command.qualityScore();
        if (qualityScore != null && (qualityScore.compareTo(BigDecimal.ZERO) < 0
                || qualityScore.compareTo(BigDecimal.valueOf(100)) > 0
                || qualityScore.stripTrailingZeros().scale() > 2)) {
            throw ApiException.badRequest("qualityScore 必须在 0 到 100 之间，且最多保留两位小数");
        }
        return new ValidatedPolicy(description, sensitivity, termCode, owner, reviewStatus, qualityScore, tags);
    }

    private ValidatedLineage validate(ColumnLineageCommand command) {
        if (command == null || command.datasourceId() == null || command.datasourceId() <= 0) {
            throw ApiException.badRequest("列血缘请求必须提供有效 datasourceId");
        }
        String sourceDatabase = HiveJdbcUrlValidator.identifier(command.sourceDatabase(), "源数据库", 160);
        String sourceTable = HiveJdbcUrlValidator.identifier(command.sourceTable(), "源表", 200);
        String sourceColumn = HiveJdbcUrlValidator.identifier(command.sourceColumn(), "源列", 200);
        String targetDatabase = HiveJdbcUrlValidator.identifier(command.targetDatabase(), "目标数据库", 160);
        String targetTable = HiveJdbcUrlValidator.identifier(command.targetTable(), "目标表", 200);
        String targetColumn = HiveJdbcUrlValidator.identifier(command.targetColumn(), "目标列", 200);
        String expression = bounded(command.expression(), "expression", 2000);
        if (command.transformType() == null
                || !command.transformType().trim().matches("[A-Za-z][A-Za-z0-9_]{0,49}")) {
            throw ApiException.badRequest("transformType 仅允许 1-50 位字母、数字和下划线，且须以字母开头");
        }
        return new ValidatedLineage(command.datasourceId(), sourceDatabase, sourceTable, sourceColumn, targetDatabase,
                targetTable, targetColumn, expression, command.transformType().trim().toUpperCase(Locale.ROOT));
    }

    private ValidatedLineage resolvePhysicalColumns(ValidatedLineage candidate) {
        String sourceColumn = requirePhysicalColumn(candidate.datasourceId(), candidate.sourceDatabase(),
                candidate.sourceTable(), candidate.sourceColumn());
        String targetColumn = requirePhysicalColumn(candidate.datasourceId(), candidate.targetDatabase(),
                candidate.targetTable(), candidate.targetColumn());
        return new ValidatedLineage(candidate.datasourceId(), candidate.sourceDatabase(), candidate.sourceTable(),
                sourceColumn, candidate.targetDatabase(), candidate.targetTable(), targetColumn, candidate.expression(),
                candidate.transformType());
    }

    private String requirePhysicalColumn(long datasourceId, String database, String table, String column) {
        List<String> json = jdbc.query("SELECT h.columns_json FROM hive_table_asset h JOIN datasource_config d "
                + "ON d.id=h.datasource_id AND d.db_type='HIVE' WHERE h.datasource_id=? AND h.database_name=? "
                + "AND h.table_name=?", (result, rowNum) -> result.getString(1), datasourceId, database, table);
        if (json.isEmpty()) {
            throw ApiException.badRequest("列血缘端点必须对应已同步或 Demo 的 Hive 表资产: " + database + "." + table);
        }
        return requirePhysicalColumn(readColumns(json.get(0)), column).name();
    }

    private static HiveMetadata.Column requirePhysicalColumn(List<HiveMetadata.Column> columns, String columnName) {
        String checked = HiveJdbcUrlValidator.identifier(columnName, "列", 200);
        return columns.stream().filter(column -> column.name().equalsIgnoreCase(checked)).findFirst()
                .orElseThrow(() -> ApiException.badRequest("物理 Hive 列不存在: " + checked));
    }

    private void requireHiveDatasource(long datasourceId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM datasource_config WHERE id=? AND db_type='HIVE'",
                Integer.class, datasourceId);
        if (count == null || count == 0) {
            throw ApiException.badRequest("Hive 数据源不存在: " + datasourceId);
        }
    }

    private void lockDatasource(long datasourceId) {
        jdbc.queryForObject("SELECT id FROM datasource_config WHERE id=? FOR UPDATE", Long.class, datasourceId);
    }

    private void requireNoDuplicate(ValidatedLineage command, Long excludedId) {
        String sql = "SELECT COUNT(*) FROM hive_column_lineage WHERE datasource_id=? AND source_database=? "
                + "AND source_table=? AND source_column=? AND target_database=? AND target_table=? "
                + "AND target_column=? AND transform_type=?" + (excludedId == null ? "" : " AND id<>" + excludedId);
        Integer count = jdbc.queryForObject(sql, Integer.class, command.datasourceId(), command.sourceDatabase(),
                command.sourceTable(), command.sourceColumn(), command.targetDatabase(), command.targetTable(),
                command.targetColumn(), command.transformType());
        if (count != null && count > 0) {
            throw ApiException.badRequest("相同的 Hive 列血缘边已存在");
        }
    }

    private boolean wouldCreateCycle(ValidatedLineage candidate, Long excludedEdgeId) {
        NodeKey source = nodeKey(candidate.datasourceId(), candidate.sourceDatabase(), candidate.sourceTable(),
                candidate.sourceColumn());
        NodeKey target = nodeKey(candidate.datasourceId(), candidate.targetDatabase(), candidate.targetTable(),
                candidate.targetColumn());
        if (source.equals(target)) {
            return true;
        }
        String sql = EDGE_SELECT + "WHERE datasource_id=?" + (excludedEdgeId == null ? "" : " AND id<>" + excludedEdgeId)
                + " ORDER BY id LIMIT " + (MAX_GRAPH_EDGES + 1);
        List<ColumnLineageEdgeView> edges = jdbc.query(sql, EDGE_MAPPER, candidate.datasourceId());
        if (edges.size() > MAX_GRAPH_EDGES) {
            throw ApiException.badRequest("列血缘图超过 " + MAX_GRAPH_EDGES + " 条边上限，无法安全验证无环性");
        }
        Map<NodeKey, List<NodeKey>> outgoing = new HashMap<>();
        for (ColumnLineageEdgeView edge : edges) {
            outgoing.computeIfAbsent(nodeKey(edge.datasourceId(), edge.sourceDatabase(), edge.sourceTable(),
                    edge.sourceColumn()), ignored -> new ArrayList<>()).add(nodeKey(edge.datasourceId(),
                            edge.targetDatabase(), edge.targetTable(), edge.targetColumn()));
        }
        Deque<NodeKey> queue = new ArrayDeque<>();
        Set<NodeKey> visited = new HashSet<>();
        queue.add(target);
        while (!queue.isEmpty()) {
            NodeKey current = queue.removeFirst();
            if (current.equals(source)) {
                return true;
            }
            if (!visited.add(current)) {
                continue;
            }
            queue.addAll(outgoing.getOrDefault(current, List.of()));
        }
        return false;
    }

    private List<ColumnNode> nodesFor(Long datasourceId, TableFilter filter, List<ColumnLineageEdgeView> edges) {
        Set<NodeKey> included = new LinkedHashSet<>();
        for (ColumnLineageEdgeView edge : edges) {
            included.add(nodeKey(edge.datasourceId(), edge.sourceDatabase(), edge.sourceTable(), edge.sourceColumn()));
            included.add(nodeKey(edge.datasourceId(), edge.targetDatabase(), edge.targetTable(), edge.targetColumn()));
        }
        Map<NodeKey, ColumnNode> assets = assets(datasourceId);
        if (filter != null && filter.database() != null && datasourceId != null) {
            assets.forEach((key, node) -> {
                if (key.database().equals(filter.database()) && key.table().equals(filter.table())) {
                    included.add(key);
                }
            });
        }
        List<ColumnNode> nodes = new ArrayList<>();
        for (NodeKey key : included) {
            nodes.add(assets.getOrDefault(key, ColumnNode.unknown(datasourceId, key)));
        }
        nodes.sort(Comparator.comparing(ColumnNode::key));
        return List.copyOf(nodes);
    }

    private Map<NodeKey, ColumnNode> assets(Long datasourceId) {
        String sql = "SELECT h.id,h.datasource_id,h.database_name,h.table_name,h.columns_json,h.tags "
                + "FROM hive_table_asset h JOIN datasource_config d ON d.id=h.datasource_id AND d.db_type='HIVE' "
                + (datasourceId == null ? "" : "WHERE h.datasource_id=? ") + "ORDER BY h.id";
        List<AssetColumns> tables = datasourceId == null
                ? jdbc.query(sql, (result, rowNum) -> mapAsset(result))
                : jdbc.query(sql, (result, rowNum) -> mapAsset(result), datasourceId);
        Map<NodeKey, ColumnNode> nodes = new LinkedHashMap<>();
        for (AssetColumns table : tables) {
            boolean demo = table.tags() != null && table.tags().toUpperCase(Locale.ROOT).contains("DEMO");
            for (HiveMetadata.Column column : readColumns(table.columnsJson())) {
                NodeKey key = nodeKey(table.datasourceId(), table.databaseName(), table.tableName(), column.name());
                nodes.put(key, new ColumnNode(table.id(), table.datasourceId(), table.databaseName(), table.tableName(),
                        column.name(), key.key(), column.type(), column.nullable(), column.comment(), column.ordinal(),
                        column.partition(), demo, true));
            }
        }
        return nodes;
    }

    private List<HiveMetadata.Column> readColumns(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<HiveMetadata.Column>>() {
            });
        }
        catch (Exception exception) {
            throw new IllegalStateException("Hive 表字段元数据无法解析", exception);
        }
    }

    private static void appendTableFilter(StringBuilder sql, List<Object> parameters, TableFilter filter) {
        if (filter == null) {
            return;
        }
        if (filter.database() == null) {
            sql.append("AND (source_table=? OR target_table=?) ");
            parameters.add(filter.table());
            parameters.add(filter.table());
        }
        else {
            sql.append("AND ((source_database=? AND source_table=?) OR (target_database=? AND target_table=?)) ");
            parameters.add(filter.database());
            parameters.add(filter.table());
            parameters.add(filter.database());
            parameters.add(filter.table());
        }
    }

    private static StoredPolicy mapPolicy(ResultSet result, int rowNum) throws SQLException {
        long updatedBy = result.getLong("updated_by");
        boolean updatedByNull = result.wasNull();
        Timestamp updatedAt = result.getTimestamp("updated_at");
        return new StoredPolicy(result.getLong("id"), result.getLong("datasource_id"),
                result.getString("database_name"), result.getString("table_name"), result.getString("column_name"),
                result.getString("description"), result.getString("sensitivity"), result.getString("term_code"),
                result.getString("owner"), result.getString("review_status"), result.getBigDecimal("quality_score"),
                result.getString("tags"), updatedByNull ? null : updatedBy,
                updatedAt == null ? null : updatedAt.toLocalDateTime());
    }

    private static ColumnLineageEdgeView mapEdge(ResultSet result, int rowNum) throws SQLException {
        long datasourceId = result.getLong("datasource_id");
        String sourceDatabase = result.getString("source_database");
        String sourceTable = result.getString("source_table");
        String sourceColumn = result.getString("source_column");
        String targetDatabase = result.getString("target_database");
        String targetTable = result.getString("target_table");
        String targetColumn = result.getString("target_column");
        long createdBy = result.getLong("created_by");
        boolean createdByNull = result.wasNull();
        Timestamp createdAt = result.getTimestamp("created_at");
        return new ColumnLineageEdgeView(result.getLong("id"), datasourceId, sourceDatabase, sourceTable, sourceColumn,
                targetDatabase, targetTable, targetColumn,
                identity(datasourceId, sourceDatabase, sourceTable, sourceColumn),
                identity(datasourceId, targetDatabase, targetTable, targetColumn), result.getString("expression"),
                result.getString("transform_type"), createdByNull ? null : createdBy,
                createdAt == null ? null : createdAt.toLocalDateTime());
    }

    private static AssetColumns mapAsset(ResultSet result) throws SQLException {
        return new AssetColumns(result.getLong("id"), result.getLong("datasource_id"),
                result.getString("database_name"), result.getString("table_name"), result.getString("columns_json"),
                result.getString("tags"));
    }

    private static String bounded(String value, String field, int maximumLength) {
        if (value != null && value.length() > maximumLength) {
            throw ApiException.badRequest(field + " 长度不能超过 " + maximumLength);
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private static NodeKey nodeKey(long datasourceId, String database, String table, String column) {
        return new NodeKey(datasourceId, normalize(database), normalize(table), normalize(column));
    }

    private static String identity(long datasourceId, String database, String table, String column) {
        return nodeKey(datasourceId, database, table, column).key();
    }

    private record StoredPolicy(long id, long datasourceId, String databaseName, String tableName, String columnName,
            String description, String sensitivity, String termCode, String owner, String reviewStatus,
            BigDecimal qualityScore, String tags, Long updatedBy, LocalDateTime updatedAt) {
    }

    private record ValidatedPolicy(String description, String sensitivity, String termCode, String owner,
            String reviewStatus, BigDecimal qualityScore, String tags) {
    }

    private record ValidatedLineage(long datasourceId, String sourceDatabase, String sourceTable, String sourceColumn,
            String targetDatabase, String targetTable, String targetColumn, String expression, String transformType) {
    }

    private record NodeKey(long datasourceId, String database, String table, String column) {
        String key() {
            return datasourceId + ":" + database + "." + table + "." + column;
        }
    }

    private record Adjacent(NodeKey node, ColumnLineageEdgeView edge) {
    }

    private record PathState(NodeKey node, List<NodeKey> path) {
    }

    private record AssetColumns(long id, long datasourceId, String databaseName, String tableName, String columnsJson,
            String tags) {
    }

    private record TableFilter(String database, String table) {
        static TableFilter parse(String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            String[] parts = value.split("\\.", -1);
            if (parts.length == 1) {
                return new TableFilter(null, HiveJdbcUrlValidator.identifier(parts[0], "表", 200));
            }
            if (parts.length == 2) {
                return new TableFilter(HiveJdbcUrlValidator.identifier(parts[0], "数据库", 160),
                        HiveJdbcUrlValidator.identifier(parts[1], "表", 200));
            }
            throw ApiException.badRequest("table 过滤条件必须是 table 或 database.table");
        }
    }

    public record ColumnPolicyCommand(String description, String sensitivity, String termCode, String owner,
            String reviewStatus, BigDecimal qualityScore, String tags) {
    }

    public record ColumnView(Long policyId, long tableId, long datasourceId, String databaseName, String tableName,
            String columnName, String name, String type, boolean nullable, String comment, int ordinal,
            boolean partition, String description, String sensitivity, String termCode, String owner,
            String reviewStatus, BigDecimal qualityScore, String tags, Long updatedBy, LocalDateTime updatedAt,
            boolean hasPolicy) {
    }

    public record ColumnLineageCommand(Long datasourceId, String sourceDatabase, String sourceTable,
            String sourceColumn, String targetDatabase, String targetTable, String targetColumn, String expression,
            String transformType) {
    }

    public record ColumnLineageEdgeView(long id, long datasourceId, String sourceDatabase, String sourceTable,
            String sourceColumn, String targetDatabase, String targetTable, String targetColumn, String source,
            String target, String expression, String transformType, Long createdBy, LocalDateTime createdAt) {
    }

    public record ColumnNode(Long tableId, long datasourceId, String databaseName, String tableName, String columnName,
            String key, String type, Boolean nullable, String comment, Integer ordinal, Boolean partition, boolean demo,
            boolean knownAsset) {
        static ColumnNode unknown(Long requestedDatasource, NodeKey key) {
            return new ColumnNode(null, requestedDatasource == null ? key.datasourceId() : requestedDatasource,
                    key.database(), key.table(), key.column(), key.key(), null, null, null, null, null, false, false);
        }
    }

    public record ColumnLineageGraph(List<ColumnNode> nodes, List<ColumnLineageEdgeView> edges, boolean truncated) {
    }

    public record ColumnLineageImpact(String root, HiveLineageService.LineageDirection direction, int maxDepth,
            boolean truncated, List<ColumnNode> nodes, List<ColumnLineageEdgeView> edges, List<List<String>> paths) {
    }
}
