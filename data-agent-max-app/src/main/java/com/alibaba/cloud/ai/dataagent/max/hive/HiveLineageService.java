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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Table-level manual/demo lineage with bounded graph reads and cycle-safe writes. */
@Service
public class HiveLineageService {

    private static final int MAX_GRAPH_EDGES = 5000;

    private static final int MAX_IMPACT_DEPTH = 12;

    private static final int MAX_IMPACT_NODES = 200;

    private static final int MAX_IMPACT_PATHS = 100;

    private static final String EDGE_SELECT = "SELECT id,datasource_id,source_database,source_table,target_database,"
            + "target_table,transform_type,transform_sql,confidence,created_by,created_at FROM hive_lineage_edge ";

    private static final RowMapper<LineageEdgeView> EDGE_MAPPER = HiveLineageService::mapEdge;

    private final JdbcTemplate jdbc;

    public HiveLineageService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public LineageEdgeView create(LineageCommand command) {
        ValidatedCommand validated = validate(command);
        requireHiveDatasource(validated.datasourceId());
        lockDatasource(validated.datasourceId());
        requireAsset(validated.datasourceId(), validated.sourceDatabase(), validated.sourceTable());
        requireAsset(validated.datasourceId(), validated.targetDatabase(), validated.targetTable());
        requireNoDuplicate(validated, null);
        if (wouldCreateCycle(validated, null)) {
            throw ApiException.badRequest("血缘边会形成有向环，已拒绝写入");
        }
        Long userId = AuthContext.find().map(CurrentUser::id).orElse(null);
        jdbc.update("INSERT INTO hive_lineage_edge(datasource_id,source_database,source_table,target_database,"
                + "target_table,transform_type,transform_sql,confidence,created_by) VALUES(?,?,?,?,?,?,?,?,?)",
                validated.datasourceId(), validated.sourceDatabase(), validated.sourceTable(),
                validated.targetDatabase(), validated.targetTable(), validated.transformType(), validated.transformSql(),
                validated.confidence(), userId);
        return jdbc.query(EDGE_SELECT + "WHERE datasource_id=? AND source_database=? AND source_table=? "
                + "AND target_database=? AND target_table=? AND transform_type=?", EDGE_MAPPER,
                validated.datasourceId(), validated.sourceDatabase(), validated.sourceTable(),
                validated.targetDatabase(), validated.targetTable(), validated.transformType()).get(0);
    }

    @Transactional
    public LineageEdgeView update(long edgeId, LineageCommand command) {
        LineageEdgeView existing = edge(edgeId);
        ValidatedCommand validated = validate(command);
        requireHiveDatasource(validated.datasourceId());
        lockDatasource(existing.datasourceId());
        if (existing.datasourceId() != validated.datasourceId()) {
            lockDatasource(validated.datasourceId());
        }
        requireAsset(validated.datasourceId(), validated.sourceDatabase(), validated.sourceTable());
        requireAsset(validated.datasourceId(), validated.targetDatabase(), validated.targetTable());
        requireNoDuplicate(validated, edgeId);
        if (wouldCreateCycle(validated, edgeId)) {
            throw ApiException.badRequest("血缘边更新会形成有向环，已拒绝写入");
        }
        jdbc.update("UPDATE hive_lineage_edge SET datasource_id=?,source_database=?,source_table=?,"
                + "target_database=?,target_table=?,transform_type=?,transform_sql=?,confidence=? WHERE id=?",
                validated.datasourceId(), validated.sourceDatabase(), validated.sourceTable(),
                validated.targetDatabase(), validated.targetTable(), validated.transformType(), validated.transformSql(),
                validated.confidence(), edgeId);
        return edge(edgeId);
    }

    @Transactional
    public void delete(long edgeId) {
        if (jdbc.update("DELETE FROM hive_lineage_edge WHERE id=?", edgeId) == 0) {
            throw ApiException.notFound("Hive 血缘边不存在: " + edgeId);
        }
    }

    public LineageEdgeView edge(long edgeId) {
        return jdbc.query(EDGE_SELECT + "WHERE id=?", EDGE_MAPPER, edgeId).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Hive 血缘边不存在: " + edgeId));
    }

    public LineageGraph graph(Long datasourceId, String tableFilter) {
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
        List<LineageEdgeView> loaded = jdbc.query(sql.toString(), EDGE_MAPPER, parameters.toArray());
        boolean truncated = loaded.size() > MAX_GRAPH_EDGES;
        List<LineageEdgeView> edges = truncated ? loaded.subList(0, MAX_GRAPH_EDGES) : loaded;
        return new LineageGraph(nodesFor(datasourceId, filter, edges), List.copyOf(edges), truncated);
    }

    public LineageImpact impact(long datasourceId, String database, String table, LineageDirection requestedDirection) {
        requireHiveDatasource(datasourceId);
        String checkedDatabase = HiveJdbcUrlValidator.identifier(database, "数据库", 160);
        String checkedTable = HiveJdbcUrlValidator.identifier(table, "表", 200);
        requireAsset(datasourceId, checkedDatabase, checkedTable);
        LineageDirection direction = requestedDirection == null ? LineageDirection.DOWNSTREAM : requestedDirection;
        List<LineageEdgeView> loaded = jdbc.query(EDGE_SELECT + "WHERE datasource_id=? ORDER BY id LIMIT "
                + (MAX_GRAPH_EDGES + 1), EDGE_MAPPER, datasourceId);
        boolean truncated = loaded.size() > MAX_GRAPH_EDGES;
        List<LineageEdgeView> edges = loaded.stream().limit(MAX_GRAPH_EDGES).toList();
        Map<NodeKey, AssetNode> assets = assets(datasourceId);
        Map<NodeKey, List<Adjacent>> adjacency = new HashMap<>();
        for (LineageEdgeView edge : edges) {
            NodeKey source = new NodeKey(edge.datasourceId(), edge.sourceDatabase(), edge.sourceTable());
            NodeKey target = new NodeKey(edge.datasourceId(), edge.targetDatabase(), edge.targetTable());
            if (direction == LineageDirection.DOWNSTREAM) {
                adjacency.computeIfAbsent(source, ignored -> new ArrayList<>()).add(new Adjacent(target, edge));
            }
            else {
                adjacency.computeIfAbsent(target, ignored -> new ArrayList<>()).add(new Adjacent(source, edge));
            }
        }
        adjacency.values().forEach(neighbors -> neighbors.sort(Comparator.comparing(adjacent -> adjacent.node().key())));
        NodeKey root = new NodeKey(datasourceId, checkedDatabase, checkedTable);
        Deque<PathState> queue = new ArrayDeque<>();
        queue.add(new PathState(root, List.of(root)));
        Set<NodeKey> discovered = new LinkedHashSet<>();
        discovered.add(root);
        Map<Long, LineageEdgeView> traversedEdges = new LinkedHashMap<>();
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
        List<AssetNode> nodes = discovered.stream().map(key -> assets.getOrDefault(key, AssetNode.unknown(datasourceId, key)))
                .toList();
        return new LineageImpact(root.key(), direction, MAX_IMPACT_DEPTH, truncated, nodes,
                List.copyOf(traversedEdges.values()), List.copyOf(paths));
    }

    private boolean wouldCreateCycle(ValidatedCommand candidate, Long excludedEdgeId) {
        NodeKey source = new NodeKey(candidate.datasourceId(), candidate.sourceDatabase(), candidate.sourceTable());
        NodeKey target = new NodeKey(candidate.datasourceId(), candidate.targetDatabase(), candidate.targetTable());
        if (source.equals(target)) {
            return true;
        }
        String sql = EDGE_SELECT + "WHERE datasource_id=?" + (excludedEdgeId == null ? "" : " AND id<>" + excludedEdgeId)
                + " ORDER BY id LIMIT " + (MAX_GRAPH_EDGES + 1);
        List<LineageEdgeView> edges = excludedEdgeId == null
                ? jdbc.query(sql, EDGE_MAPPER, candidate.datasourceId())
                : jdbc.query(sql, EDGE_MAPPER, candidate.datasourceId());
        if (edges.size() > MAX_GRAPH_EDGES) {
            throw ApiException.badRequest("血缘图超过 " + MAX_GRAPH_EDGES + " 条边上限，无法安全验证无环性");
        }
        Map<NodeKey, List<NodeKey>> outgoing = new HashMap<>();
        for (LineageEdgeView edge : edges) {
            outgoing.computeIfAbsent(new NodeKey(edge.datasourceId(), edge.sourceDatabase(), edge.sourceTable()),
                    ignored -> new ArrayList<>()).add(new NodeKey(edge.datasourceId(), edge.targetDatabase(),
                            edge.targetTable()));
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

    private List<AssetNode> nodesFor(Long datasourceId, TableFilter filter, List<LineageEdgeView> edges) {
        Set<NodeKey> included = new LinkedHashSet<>();
        for (LineageEdgeView edge : edges) {
            included.add(new NodeKey(edge.datasourceId(), edge.sourceDatabase(), edge.sourceTable()));
            included.add(new NodeKey(edge.datasourceId(), edge.targetDatabase(), edge.targetTable()));
        }
        if (filter != null && filter.database() != null && datasourceId != null) {
            included.add(new NodeKey(datasourceId, filter.database(), filter.table()));
        }
        List<AssetNode> nodes = new ArrayList<>();
        for (AssetNode asset : assets(datasourceId).values()) {
            if (included.contains(new NodeKey(asset.datasourceId(), asset.databaseName(), asset.tableName()))) {
                nodes.add(asset);
            }
        }
        Set<NodeKey> found = new HashSet<>();
        nodes.forEach(node -> found.add(new NodeKey(node.datasourceId(), node.databaseName(), node.tableName())));
        included.stream().filter(key -> !found.contains(key)).forEach(key -> nodes.add(AssetNode.unknown(datasourceId, key)));
        nodes.sort(Comparator.comparing(AssetNode::key));
        return List.copyOf(nodes);
    }

    private Map<NodeKey, AssetNode> assets(Long datasourceId) {
        String sql = "SELECT h.id,h.datasource_id,h.database_name,h.table_name,h.description,h.tags "
                + "FROM hive_table_asset h JOIN datasource_config d ON d.id=h.datasource_id AND d.db_type='HIVE' "
                + (datasourceId == null ? "" : "WHERE h.datasource_id=? ") + "ORDER BY h.id";
        List<AssetNode> assets = datasourceId == null
                ? jdbc.query(sql, (result, rowNum) -> mapNode(result))
                : jdbc.query(sql, (result, rowNum) -> mapNode(result), datasourceId);
        Map<NodeKey, AssetNode> byKey = new LinkedHashMap<>();
        for (AssetNode asset : assets) {
            byKey.put(new NodeKey(asset.datasourceId(), asset.databaseName(), asset.tableName()), asset);
        }
        return byKey;
    }

    private void requireNoDuplicate(ValidatedCommand command, Long excludedId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM hive_lineage_edge WHERE datasource_id=? "
                + "AND source_database=? AND source_table=? AND target_database=? AND target_table=? "
                + "AND transform_type=?" + (excludedId == null ? "" : " AND id<>" + excludedId), Integer.class,
                command.datasourceId(), command.sourceDatabase(), command.sourceTable(), command.targetDatabase(),
                command.targetTable(), command.transformType());
        if (count != null && count > 0) {
            throw ApiException.badRequest("相同的 Hive 血缘边已存在");
        }
    }

    private ValidatedCommand validate(LineageCommand command) {
        if (command == null || command.datasourceId() == null || command.datasourceId() <= 0) {
            throw ApiException.badRequest("血缘请求必须提供有效 datasourceId");
        }
        String sourceDatabase = HiveJdbcUrlValidator.identifier(command.sourceDatabase(), "源数据库", 160);
        String sourceTable = HiveJdbcUrlValidator.identifier(command.sourceTable(), "源表", 200);
        String targetDatabase = HiveJdbcUrlValidator.identifier(command.targetDatabase(), "目标数据库", 160);
        String targetTable = HiveJdbcUrlValidator.identifier(command.targetTable(), "目标表", 200);
        if (command.transformType() == null || !command.transformType().matches("[A-Za-z][A-Za-z0-9_]{0,49}")) {
            throw ApiException.badRequest("transformType 仅允许 1-50 位字母、数字和下划线");
        }
        String transformSql = command.transformSql();
        if (transformSql != null && transformSql.length() > 8000) {
            throw ApiException.badRequest("transformSql 长度不能超过 8000");
        }
        double confidence = command.confidence() == null ? 100 : command.confidence();
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 100) {
            throw ApiException.badRequest("confidence 必须在 0 到 100 之间");
        }
        return new ValidatedCommand(command.datasourceId(), sourceDatabase, sourceTable, targetDatabase, targetTable,
                command.transformType().toUpperCase(Locale.ROOT), transformSql, BigDecimal.valueOf(confidence));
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

    private void requireAsset(long datasourceId, String database, String table) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM hive_table_asset WHERE datasource_id=? "
                + "AND database_name=? AND table_name=?", Integer.class, datasourceId, database, table);
        if (count == null || count == 0) {
            throw ApiException.badRequest("血缘端点必须对应已同步或 Demo 的 Hive 表资产: " + database + "." + table);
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

    private static LineageEdgeView mapEdge(ResultSet result, int rowNum) throws SQLException {
        String sourceDatabase = result.getString("source_database");
        String sourceTable = result.getString("source_table");
        String targetDatabase = result.getString("target_database");
        String targetTable = result.getString("target_table");
        long datasourceId = result.getLong("datasource_id");
        BigDecimal confidence = result.getBigDecimal("confidence");
        Timestamp created = result.getTimestamp("created_at");
        long createdBy = result.getLong("created_by");
        boolean createdByNull = result.wasNull();
        return new LineageEdgeView(result.getLong("id"), datasourceId, sourceDatabase, sourceTable,
                targetDatabase, targetTable, datasourceId + ":" + sourceDatabase + "." + sourceTable,
                datasourceId + ":" + targetDatabase + "." + targetTable, result.getString("transform_type"),
                result.getString("transform_sql"), confidence, createdByNull ? null : createdBy,
                created == null ? null : created.toLocalDateTime());
    }

    private static AssetNode mapNode(ResultSet result) throws SQLException {
        String database = result.getString("database_name");
        String table = result.getString("table_name");
        String tags = result.getString("tags");
        boolean demo = tags != null && tags.toUpperCase(Locale.ROOT).contains("DEMO");
        long datasourceId = result.getLong("datasource_id");
        return new AssetNode(result.getLong("id"), datasourceId, database, table,
                datasourceId + ":" + database + "." + table, result.getString("description"), demo, true);
    }

    private record NodeKey(long datasourceId, String database, String table) {
        String key() {
            return datasourceId + ":" + database + "." + table;
        }
    }

    private record Adjacent(NodeKey node, LineageEdgeView edge) {
    }

    private record PathState(NodeKey node, List<NodeKey> path) {
    }

    private record ValidatedCommand(long datasourceId, String sourceDatabase, String sourceTable,
            String targetDatabase, String targetTable, String transformType, String transformSql,
            BigDecimal confidence) {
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

    public enum LineageDirection {
        UPSTREAM, DOWNSTREAM
    }

    public record LineageCommand(Long datasourceId, String sourceDatabase, String sourceTable, String targetDatabase,
            String targetTable, String transformType, String transformSql, Double confidence) {
    }

    public record LineageEdgeView(long id, long datasourceId, String sourceDatabase, String sourceTable,
            String targetDatabase, String targetTable, String source, String target, String transformType,
            String transformSql, BigDecimal confidence, Long createdBy, LocalDateTime createdAt) {
    }

    public record AssetNode(Long id, Long datasourceId, String databaseName, String tableName, String key,
            String description, boolean demo, boolean knownAsset) {
        static AssetNode unknown(Long requestedDatasource, NodeKey key) {
            return new AssetNode(null, requestedDatasource == null ? key.datasourceId() : requestedDatasource,
                    key.database(), key.table(), key.key(), null, false, false);
        }
    }

    public record LineageGraph(List<AssetNode> nodes, List<LineageEdgeView> edges, boolean truncated) {
    }

    public record LineageImpact(String root, LineageDirection direction, int maxDepth, boolean truncated,
            List<AssetNode> nodes, List<LineageEdgeView> edges, List<List<String>> paths) {
    }
}
