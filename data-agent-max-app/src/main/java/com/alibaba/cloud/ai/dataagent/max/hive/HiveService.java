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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.ai.ModelChatService;
import com.alibaba.cloud.ai.dataagent.max.ai.ModelConnection;
import com.alibaba.cloud.ai.dataagent.max.ai.ModelService;
import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Hive connection, metadata asset and deterministic/AI table interpretation service. */
@Service
public class HiveService {

    private static final int MAX_TABLE_RESULTS = 500;

    private static final RowMapper<StoredDatasource> DATASOURCE_MAPPER = (result, rowNum) -> new StoredDatasource(
            result.getLong("id"), result.getString("name"), result.getString("db_type"),
            result.getString("jdbc_url"), result.getString("username"), result.getString("password_secret"),
            result.getBoolean("enabled"), result.getString("last_test_status"),
            result.getString("last_test_message"), dateTime(result, "last_tested_at"),
            dateTime(result, "created_at"));

    private final JdbcTemplate jdbc;

    private final SecretCipher cipher;

    private final HiveJdbcClient client;

    private final HiveMetadataReader metadataReader;

    private final TransactionTemplate transactions;

    private final ObjectMapper objectMapper;

    private final ModelChatService modelChat;

    private final ModelService models;

    private final RowMapper<HiveTableView> tableMapper = this::mapTable;

    public HiveService(JdbcTemplate jdbc, SecretCipher cipher, HiveJdbcClient client,
            HiveMetadataReader metadataReader, TransactionTemplate transactions, ObjectMapper objectMapper,
            ModelChatService modelChat, ModelService models) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.client = client;
        this.metadataReader = metadataReader;
        this.transactions = transactions;
        this.objectMapper = objectMapper;
        this.modelChat = modelChat;
        this.models = models;
    }

    public List<HiveDatasourceView> listDatasources() {
        return jdbc.query(datasourceSelect() + " WHERE db_type='HIVE' ORDER BY id", DATASOURCE_MAPPER)
                .stream().map(this::toDatasourceView).toList();
    }

    /** Used by the existing datasource controller's HIVE test branch. */
    public HiveConnectionTestView testConnection(long datasourceId) {
        StoredDatasource datasource = findDatasource(datasourceId);
        if (isDemo(datasource)) {
            String message = "DEMO 占位连接：未发起网络请求，也未连接或验证真实 CDH 集群";
            persistTest(datasourceId, "DEMO", message);
            return new HiveConnectionTestView(false, message, 0, true);
        }
        long started = System.nanoTime();
        HiveJdbcClient.ConnectionTestResult result;
        try {
            result = client.test(connectionDetails(datasource));
        }
        catch (RuntimeException exception) {
            String password = decrypt(datasource.passwordSecret());
            result = new HiveJdbcClient.ConnectionTestResult(false, HiveJdbcClient.safeMessage(exception, password),
                    (System.nanoTime() - started) / 1_000_000);
        }
        persistTest(datasourceId, result.success() ? "SUCCESS" : "FAILED", result.message());
        return new HiveConnectionTestView(result.success(), result.message(), result.latencyMs(), false);
    }

    /** Fetch first, then atomically replace local assets; failed remote reads leave the old snapshot intact. */
    public HiveSyncResult sync(long datasourceId) {
        StoredDatasource datasource = findDatasource(datasourceId);
        if (!datasource.enabled()) {
            throw ApiException.badRequest("Hive 数据源已停用，不能同步");
        }
        if (isDemo(datasource)) {
            throw ApiException.badRequest("DEMO 数据源仅提供本地演示元数据，未连接真实 CDH，不能执行 JDBC 同步");
        }
        long started = System.nanoTime();
        final HiveMetadata.Snapshot snapshot;
        try {
            snapshot = metadataReader.read(connectionDetails(datasource));
        }
        catch (HiveJdbcClient.HiveJdbcException exception) {
            throw ApiException.badRequest(exception.getMessage());
        }
        HiveSyncResult stored = transactions.execute(status -> replaceSnapshot(datasourceId, snapshot,
                (System.nanoTime() - started) / 1_000_000));
        if (stored == null) {
            throw new IllegalStateException("Hive 元数据事务未返回结果");
        }
        return stored;
    }

    public List<HiveTableView> listTables(Long datasourceId, String database, String query) {
        TableQuery filter = tableQuery(datasourceId, database, query);
        String sql = tableSelect() + filter.fromAndWhere()
                + "ORDER BY h.datasource_id,h.database_name,h.table_name LIMIT " + MAX_TABLE_RESULTS;
        return jdbc.query(sql, tableMapper, filter.parameters().toArray());
    }

    public PageResponse<HiveTableView> listTables(Long datasourceId, String database, String query,
            PageRequest request) {
        TableQuery filter = tableQuery(datasourceId, database, query);
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM hive_table_asset h" + filter.fromAndWhere(),
                Long.class, filter.parameters().toArray());
        long total = counted == null ? 0 : counted;
        List<HiveTableView> items = List.of();
        if (request.offset() < total) {
            List<Object> pageArgs = new ArrayList<>(filter.parameters());
            pageArgs.add(request.size());
            pageArgs.add(request.offset());
            items = jdbc.query(tableSelect() + filter.fromAndWhere()
                    + "ORDER BY h.datasource_id,h.database_name,h.table_name LIMIT ? OFFSET ?", tableMapper,
                    pageArgs.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    private TableQuery tableQuery(Long datasourceId, String database, String query) {
        if (datasourceId != null) {
            findDatasource(datasourceId);
        }
        StringBuilder from = new StringBuilder(
                " JOIN datasource_config d ON d.id=h.datasource_id AND d.db_type='HIVE' WHERE 1=1 ");
        List<Object> parameters = new ArrayList<>();
        if (datasourceId != null) {
            from.append("AND h.datasource_id=? ");
            parameters.add(datasourceId);
        }
        if (database != null && !database.isBlank()) {
            from.append("AND h.database_name=? ");
            parameters.add(HiveJdbcUrlValidator.identifier(database, "数据库", 160));
        }
        if (query != null && !query.isBlank()) {
            if (query.length() > 100) {
                throw ApiException.badRequest("表搜索关键字长度不能超过 100");
            }
            String like = "%" + escapeLike(query.trim().toLowerCase(Locale.ROOT)) + "%";
            from.append("AND (LOWER(h.database_name) LIKE ? ESCAPE '\\' "
                    + "OR LOWER(h.table_name) LIKE ? ESCAPE '\\' OR LOWER(h.description) LIKE ? ESCAPE '\\') ");
            parameters.add(like);
            parameters.add(like);
            parameters.add(like);
        }
        return new TableQuery(from.toString(), parameters);
    }

    public HiveTableView table(long tableId) {
        return jdbc.query(tableSelect() + " WHERE h.id=?", tableMapper, tableId).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Hive 表资产不存在: " + tableId));
    }

    public HiveTableView updateDescription(long tableId, String description) {
        table(tableId);
        if (description == null || description.length() > 4000) {
            throw ApiException.badRequest("表描述不能为空且长度不能超过 4000");
        }
        jdbc.update("UPDATE hive_table_asset SET description=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                description, tableId);
        return table(tableId);
    }

    public HiveTableInterpretation interpret(long tableId, Long modelId) {
        HiveTableView table = table(tableId);
        HiveTableInterpretation fallback = deterministicInterpretation(table);
        String systemPrompt = "你是谨慎的 Hive 元数据分析师。仅根据给出的表名、描述、字段、分区和血缘解释表用途。"
                + "不要编造行数、业务口径或真实集群验证结果；DEMO 数据必须明确称为演示。返回简洁中文纯文本。";
        String userPrompt = interpretationPrompt(table);
        try {
            String modelName = models.resolveForPlanning(modelId)
                    .map(connection -> connection.provider() + "/" + connection.model()).orElse("unconfigured");
            String summary = modelChat.chat(systemPrompt, userPrompt, modelId);
            if (summary == null || summary.isBlank()) {
                throw new IllegalStateException("模型返回空表解读");
            }
            return new HiveTableInterpretation(summary.trim(), fallback.grain(), fallback.keys(), fallback.partitions(),
                    fallback.joins(), fallback.qualitySuggestions(), fallback.usageScenarios(), "AI", modelName);
        }
        catch (RuntimeException exception) {
            return fallback;
        }
    }

    /** Internal HIVE-only details for the workspace datasource integration. */
    public HiveConnectionDetails connectionDetails(long datasourceId) {
        return connectionDetails(findDatasource(datasourceId));
    }

    private HiveSyncResult replaceSnapshot(long datasourceId, HiveMetadata.Snapshot snapshot, long elapsedMillis) {
        List<ExistingTable> existing = jdbc.query(
                "SELECT id,database_name,table_name FROM hive_table_asset WHERE datasource_id=?",
                (result, rowNum) -> new ExistingTable(result.getLong("id"), result.getString("database_name"),
                        result.getString("table_name")), datasourceId);
        Map<TableKey, Long> existingIds = new HashMap<>();
        for (ExistingTable table : existing) {
            existingIds.put(new TableKey(table.databaseName(), table.tableName()), table.id());
        }
        Set<TableKey> received = new HashSet<>();
        for (HiveMetadata.Table table : snapshot.tables()) {
            TableKey key = new TableKey(table.databaseName(), table.tableName());
            if (!received.add(key)) {
                throw new IllegalArgumentException("Hive 元数据快照包含重复表标识");
            }
            String columnsJson = columnsJson(table.columns());
            String partitions = String.join(",", table.partitionColumns());
            Long id = existingIds.get(key);
            if (id == null) {
                jdbc.update("INSERT INTO hive_table_asset(datasource_id,database_name,table_name,table_type,"
                        + "description,owner,location,input_format,output_format,serde_lib,partition_columns,columns_json,"
                        + "row_count,size_bytes,tags,last_synced_at,updated_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?, 'SYNCED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                        datasourceId, table.databaseName(), table.tableName(), table.tableType(), table.remarks(),
                        table.owner(), table.location(), table.inputFormat(), table.outputFormat(), table.serdeLib(),
                        partitions, columnsJson, table.rowCount(), table.sizeBytes());
            }
            else {
                // A non-null human-owned description always wins over subsequent remote remarks.
                jdbc.update("UPDATE hive_table_asset SET table_type=?,"
                        + "description=CASE WHEN description IS NULL THEN ? ELSE description END,"
                        + "owner=?,location=?,input_format=?,output_format=?,serde_lib=?,partition_columns=?,"
                        + "columns_json=?,row_count=?,size_bytes=?,last_synced_at=CURRENT_TIMESTAMP,"
                        + "updated_at=CURRENT_TIMESTAMP WHERE id=?", table.tableType(), table.remarks(), table.owner(),
                        table.location(), table.inputFormat(), table.outputFormat(), table.serdeLib(), partitions,
                        columnsJson, table.rowCount(), table.sizeBytes(), id);
            }
        }
        for (ExistingTable table : existing) {
            if (!received.contains(new TableKey(table.databaseName(), table.tableName()))) {
                jdbc.update("DELETE FROM hive_table_asset WHERE id=?", table.id());
            }
        }
        return new HiveSyncResult(datasourceId, snapshot.databases(), snapshot.tables().size(), snapshot.columns(),
                snapshot.warnings(), elapsedMillis);
    }

    private HiveTableInterpretation deterministicInterpretation(HiveTableView table) {
        List<String> keys = table.columns().stream().map(HiveMetadata.Column::name)
                .filter(name -> name.equalsIgnoreCase("id") || name.toLowerCase(Locale.ROOT).endsWith("_id")
                        || name.toLowerCase(Locale.ROOT).endsWith("_code"))
                .limit(8).toList();
        String demoPrefix = table.demo() ? "[DEMO 本地演示元数据] " : "";
        String description = table.description() == null || table.description().isBlank()
                ? "尚无人工业务描述，以下仅依据物理元数据整理" : table.description();
        String summary = demoPrefix + table.databaseName() + "." + table.tableName() + " 是 "
                + (table.tableType() == null ? "Hive 表" : table.tableType()) + "，包含 " + table.columns().size()
                + " 个字段。" + description + "。本解读为确定性本地回退，未获得远端 AI 解读。";
        String grain = keys.isEmpty() ? "未从物理元数据识别主键；记录粒度需由表负责人确认"
                : "候选业务键为 " + String.join(", ", keys) + "；实际记录粒度与唯一性仍需验证";
        List<String> joins = lineageJoins(table);
        if (joins.isEmpty() && !keys.isEmpty()) {
            joins = keys.stream().limit(4).map(key -> "可探索 " + key + " 的同键关联，执行前必须验证连接基数").toList();
        }
        if (joins.isEmpty()) {
            joins = List.of("当前无可用表级血缘或候选键；请先补充元数据再设计关联");
        }
        List<String> quality = new ArrayList<>();
        quality.add(keys.isEmpty() ? "补充主键或业务唯一键定义，并检查重复记录" : "检查候选键 " + String.join(",", keys) + " 的非空率与重复率");
        quality.add("核对关键字段空值、异常枚举值及跨表引用完整性");
        if (!table.partitionColumns().isEmpty()) {
            quality.add("查询应使用分区字段 " + String.join(",", table.partitionColumns()) + " 裁剪，并检查分区倾斜");
        }
        else {
            quality.add("未识别分区字段；大表查询前确认扫描量并评估分区策略");
        }
        quality.add("补充负责人、更新频率和数据新鲜度监控；质量建议不代表已执行质量检测");
        return new HiveTableInterpretation(summary, grain, keys, table.partitionColumns(), List.copyOf(joins),
                List.copyOf(quality), usageScenarios(table.tableName()), "LOCAL_FALLBACK", "deterministic-hive-metadata-v1");
    }

    private List<String> lineageJoins(HiveTableView table) {
        List<String> joins = new ArrayList<>();
        jdbc.query("SELECT source_database,source_table,target_database,target_table FROM hive_lineage_edge "
                + "WHERE datasource_id=? AND ((source_database=? AND source_table=?) "
                + "OR (target_database=? AND target_table=?)) ORDER BY id LIMIT 16", result -> {
                    if (result.getString("source_table").equals(table.tableName())
                            && result.getString("source_database").equals(table.databaseName())) {
                        joins.add("下游影响：" + result.getString("target_database") + "." + result.getString("target_table"));
                    }
                    else {
                        joins.add("上游来源：" + result.getString("source_database") + "." + result.getString("source_table"));
                    }
                }, table.datasourceId(), table.databaseName(), table.tableName(), table.databaseName(), table.tableName());
        return joins;
    }

    private String interpretationPrompt(HiveTableView table) {
        StringBuilder prompt = new StringBuilder("表：").append(table.databaseName()).append('.').append(table.tableName())
                .append("\n类型：").append(table.tableType()).append("\n人工描述：").append(table.description())
                .append("\n分区：").append(table.partitionColumns()).append("\nDEMO：").append(table.demo())
                .append("\n字段（最多80个）：\n");
        table.columns().stream().limit(80).forEach(column -> prompt.append(column.ordinal()).append(' ')
                .append(column.name()).append(' ').append(column.type()).append(" nullable=")
                .append(column.nullable()).append(" partition=").append(column.partition()).append(" comment=")
                .append(column.comment()).append('\n'));
        prompt.append("已知表级关系：").append(lineageJoins(table));
        return prompt.toString();
    }

    private List<String> usageScenarios(String tableName) {
        String name = tableName.toLowerCase(Locale.ROOT);
        if (name.contains("order") || name.contains("sales")) {
            return List.of("订单与收入趋势分析", "区域、渠道或商品维度下钻", "在确认粒度后构建经营汇总");
        }
        if (name.contains("customer")) {
            return List.of("客户画像与分层", "留存和复购分析", "客户维度关联前的基数核验");
        }
        if (name.contains("product") || name.contains("inventory")) {
            return List.of("商品结构与销售排行", "库存或商品维度分析", "按业务日期观察变化");
        }
        return List.of("经负责人确认口径后的主题分析", "作为有界血缘影响分析的节点", "元数据质量与分区使用审查");
    }

    private HiveTableView mapTable(ResultSet result, int rowNum) throws SQLException {
        List<HiveMetadata.Column> columns = readColumns(result.getString("columns_json"));
        String partitions = result.getString("partition_columns");
        List<String> partitionList = partitions == null || partitions.isBlank() ? List.of()
                : List.of(partitions.split(","));
        String tags = result.getString("tags");
        return new HiveTableView(result.getLong("id"), result.getLong("datasource_id"),
                result.getString("database_name"), result.getString("table_name"), result.getString("table_type"),
                result.getString("description"), result.getString("owner"), result.getString("location"),
                result.getString("input_format"), result.getString("output_format"), result.getString("serde_lib"),
                partitionList, columns, nullableLong(result, "row_count"), nullableLong(result, "size_bytes"),
                result.getBigDecimal("quality_score"), tags, dateTime(result, "last_synced_at"),
                dateTime(result, "created_at"), dateTime(result, "updated_at"), hasDemoTag(tags));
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

    private String columnsJson(List<HiveMetadata.Column> columns) {
        try {
            return objectMapper.writeValueAsString(columns);
        }
        catch (Exception exception) {
            throw new IllegalStateException("Hive 表字段元数据无法序列化", exception);
        }
    }

    private StoredDatasource findDatasource(long id) {
        StoredDatasource datasource = jdbc.query(datasourceSelect() + " WHERE id=?", DATASOURCE_MAPPER, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("数据源不存在: " + id));
        if (!"HIVE".equals(datasource.dbType())) {
            throw ApiException.badRequest("数据源不是 HIVE 类型: " + id);
        }
        HiveJdbcUrlValidator.validate(datasource.jdbcUrl());
        return datasource;
    }

    private HiveConnectionDetails connectionDetails(StoredDatasource datasource) {
        return new HiveConnectionDetails(datasource.id(), datasource.jdbcUrl(), datasource.username(),
                decrypt(datasource.passwordSecret()), isDemo(datasource));
    }

    private String decrypt(String secret) {
        return secret == null || secret.isBlank() ? "" : cipher.decrypt(secret);
    }

    private HiveDatasourceView toDatasourceView(StoredDatasource datasource) {
        return new HiveDatasourceView(datasource.id(), datasource.name(), datasource.dbType(), datasource.jdbcUrl(),
                datasource.username(), datasource.enabled(), datasource.lastTestStatus(), datasource.lastTestMessage(),
                datasource.lastTestedAt(), datasource.createdAt(), isDemo(datasource));
    }

    private boolean isDemo(StoredDatasource datasource) {
        String url = datasource.jdbcUrl().toLowerCase(Locale.ROOT);
        return url.contains(".invalid") || "DEMO".equals(datasource.lastTestStatus());
    }

    private void persistTest(long id, String status, String message) {
        jdbc.update("UPDATE datasource_config SET last_test_status=?,last_test_message=?,"
                + "last_tested_at=CURRENT_TIMESTAMP WHERE id=?", status, message.substring(0, Math.min(500, message.length())), id);
    }

    private static String datasourceSelect() {
        return "SELECT id,name,db_type,jdbc_url,username,password_secret,enabled,last_test_status,"
                + "last_test_message,last_tested_at,created_at FROM datasource_config";
    }

    private static String tableSelect() {
        return "SELECT h.id,h.datasource_id,h.database_name,h.table_name,h.table_type,h.description,h.owner,"
                + "h.location,h.input_format,h.output_format,h.serde_lib,h.partition_columns,h.columns_json,"
                + "h.row_count,h.size_bytes,h.quality_score,h.tags,h.last_synced_at,h.created_at,h.updated_at "
                + "FROM hive_table_asset h";
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static boolean hasDemoTag(String tags) {
        return tags != null && tags.toUpperCase(Locale.ROOT).matches(".*(?:^|,)DEMO(?:,|$).*");
    }

    private static Long nullableLong(ResultSet result, String column) throws SQLException {
        long value = result.getLong(column);
        return result.wasNull() ? null : value;
    }

    private static LocalDateTime dateTime(ResultSet result, String column) throws SQLException {
        Timestamp timestamp = result.getTimestamp(column);
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private record StoredDatasource(long id, String name, String dbType, String jdbcUrl, String username,
            String passwordSecret, boolean enabled, String lastTestStatus, String lastTestMessage,
            LocalDateTime lastTestedAt, LocalDateTime createdAt) {
    }

    private record ExistingTable(long id, String databaseName, String tableName) {
    }

    private record TableKey(String databaseName, String tableName) {
    }

    private record TableQuery(String fromAndWhere, List<Object> parameters) {
    }

    public record HiveDatasourceView(long id, String name, String dbType, String jdbcUrl, String username,
            boolean enabled, String lastTestStatus, String lastTestMessage, LocalDateTime lastTestedAt,
            LocalDateTime createdAt, boolean demo) {
    }

    public record HiveConnectionTestView(boolean success, String message, long latencyMs, boolean demo) {
        public Map<String, Object> asMap() {
            return Map.of("success", success, "message", message, "latencyMs", latencyMs, "demo", demo);
        }
    }

    public record HiveSyncResult(long datasourceId, long databases, long tables, long columns,
            List<String> warnings, long durationMs) {
    }

    public record HiveTableView(long id, long datasourceId, String databaseName, String tableName, String tableType,
            String description, String owner, String location, String inputFormat, String outputFormat,
            String serdeLib, List<String> partitionColumns, List<HiveMetadata.Column> columns, Long rowCount,
            Long sizeBytes, BigDecimal qualityScore, String tags, LocalDateTime lastSyncedAt,
            LocalDateTime createdAt, LocalDateTime updatedAt, boolean demo) {
    }

    public record HiveTableInterpretation(String summary, String grain, List<String> keys, List<String> partitions,
            List<String> joins, List<String> qualitySuggestions, List<String> usageScenarios, String source,
            String model) {
    }
}
