/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.fusion;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.fusion.ExternalQueryExecutor.SourceResult;
import com.alibaba.cloud.ai.dataagent.max.fusion.ExternalQueryExecutor.SqlTrace;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FusionService {

    public static final int DEFAULT_FAN_OUT_LIMIT = 1000;

    public static final int MAX_FAN_OUT_LIMIT = 10_000;

    private static final int MAX_JOIN_ROWS = 10_000;

    private static final Logger log = LoggerFactory.getLogger(FusionService.class);

    private static final String SELECT = "SELECT f.id,f.datasource_id,f.name,f.sql_text,f.owner_id,f.enabled,"
            + "f.created_at,f.updated_at,d.name AS datasource_name,d.db_type,d.jdbc_url,d.username,"
            + "d.password_secret,d.enabled AS datasource_enabled FROM fusion_dataset f "
            + "JOIN datasource_config d ON d.id=f.datasource_id ";

    private final JdbcTemplate jdbc;

    private final ExternalQueryExecutor executor;

    private final FusionSqlGuard guard;

    public FusionService(JdbcTemplate jdbc, ExternalQueryExecutor executor, FusionSqlGuard guard) {
        this.jdbc = jdbc;
        this.executor = executor;
        this.guard = guard;
    }

    @Transactional
    public DatasetView create(@Valid DatasetRequest request) {
        CurrentUser user = AuthContext.current();
        Datasource datasource = datasource(request.datasourceId());
        if (!datasource.enabled()) {
            throw ApiException.badRequest("数据源已停用，不能注册融合数据集");
        }
        executor.validateDatasource(datasource.dbType(), datasource.jdbcUrl());
        String sql = guard.inspect(request.sqlText());
        String name = request.name().trim();
        Long existing = jdbc.query("SELECT id FROM fusion_dataset WHERE owner_id=? AND name=?", rs -> {
            return rs.next() ? rs.getLong(1) : null;
        }, user.id(), name);
        if (existing != null) {
            throw ApiException.badRequest("同一所有者的数据集名称必须唯一");
        }
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("INSERT INTO fusion_dataset(datasource_id,name,"
                    + "sql_text,owner_id,enabled) VALUES(?,?,?,?,?)", new String[] { "id" });
            statement.setLong(1, datasource.id());
            statement.setString(2, name);
            statement.setString(3, sql);
            statement.setLong(4, user.id());
            statement.setBoolean(5, request.enabled() == null || request.enabled());
            return statement;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("融合数据集创建后未返回 ID");
        }
        return dataset(keys.getKey().longValue(), user).view();
    }

    @Transactional(readOnly = true)
    public List<DatasetView> list() {
        CurrentUser user = AuthContext.current();
        return findAccessible(user, null, 0).stream().map(RegisteredDataset::view).toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<DatasetView> list(PageRequest page) {
        CurrentUser user = AuthContext.current();
        long total = countAccessible(user);
        List<DatasetView> items = findAccessible(user, page, (int) Math.min(Integer.MAX_VALUE, page.offset())).stream()
                .map(RegisteredDataset::view).toList();
        return PageResponse.of(items, page, total);
    }

    @Transactional(readOnly = true)
    public OverviewView overview() {
        CurrentUser user = AuthContext.current();
        Map<String, Long> byType = new LinkedHashMap<>();
        byType.put("H2", 0L);
        byType.put("MYSQL", 0L);
        byType.put("POSTGRESQL", 0L);
        byType.put("HIVE", 0L);
        String sql = "SELECT d.db_type,COUNT(*) FROM fusion_dataset f JOIN datasource_config d ON d.id=f.datasource_id "
                + accessWhere(user) + " GROUP BY d.db_type ORDER BY d.db_type";
        jdbc.query(sql, rs -> {
            String type = rs.getString(1);
            if (byType.containsKey(type)) {
                byType.put(type, rs.getLong(2));
            }
        }, accessArgs(user));
        long total = byType.values().stream().mapToLong(Long::longValue).sum();
        return new OverviewView(total, Collections.unmodifiableMap(byType));
    }

    @Transactional
    public Map<String, Boolean> delete(long id) {
        CurrentUser user = AuthContext.current();
        dataset(id, user);
        int deleted = user.isAdmin() ? jdbc.update("DELETE FROM fusion_dataset WHERE id=?", id)
                : jdbc.update("DELETE FROM fusion_dataset WHERE id=? AND owner_id=?", id, user.id());
        if (deleted != 1) {
            throw ApiException.notFound("融合数据集不存在或不可见");
        }
        return Map.of("deleted", true);
    }

    public QueryView query(@Valid QueryRequest request) {
        CurrentUser user = AuthContext.current();
        String traceId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        try {
            QueryView result = executeQuery(request, user, traceId);
            audit(traceId, user, request, "LEFT DATASET SQL:\n" + result.sqlTrace().get(0).sql()
                    + "\nRIGHT DATASET INDEPENDENT SQL:\n" + result.sqlTrace().get(1).sql(), "SUCCEEDED",
                    result.returnedCount(), started, null);
            return result;
        }
        catch (RuntimeException ex) {
            String safe = ex instanceof ApiException ? ex.getMessage() : "融合查询执行失败";
            audit(traceId, user, request, "No cross-source SQL executed", "FAILED", 0, started, safe);
            throw ex;
        }
    }

    private QueryView executeQuery(QueryRequest request, CurrentUser user, String traceId) {
        if (request.leftDatasetId() == null || request.rightDatasetId() == null) {
            throw ApiException.badRequest("左右 datasetId 均不能为空");
        }
        int limit = request.limit() == null ? ExternalQueryExecutor.MAX_ROWS : request.limit();
        if (limit < 1 || limit > ExternalQueryExecutor.MAX_ROWS) {
            throw ApiException.badRequest("每侧及输出 limit 必须在 1 到 200 之间");
        }
        int fanOutLimit = request.maxFanOut() == null ? DEFAULT_FAN_OUT_LIMIT : request.maxFanOut();
        if (fanOutLimit < 1 || fanOutLimit > MAX_FAN_OUT_LIMIT) {
            throw ApiException.badRequest("maxFanOut 必须在 1 到 10000 之间");
        }
        String joinType = request.joinType() == null ? "INNER" : request.joinType().trim().toUpperCase(Locale.ROOT);
        if (!joinType.equals("INNER") && !joinType.equals("LEFT")) {
            throw ApiException.badRequest("joinType 仅支持 INNER 或 LEFT");
        }
        String leftKeyName = keyName(request.leftJoinKey(), request.joinKey());
        String rightKeyName = keyName(request.rightJoinKey(), request.joinKey());
        RegisteredDataset left = dataset(request.leftDatasetId(), user);
        RegisteredDataset right = dataset(request.rightDatasetId(), user);

        SourceResult leftResult = executor.execute(left, "left", limit);
        SourceResult rightResult = executor.execute(right, "right", limit);
        int leftKey = resultKey(leftResult.columns(), leftKeyName, "left");
        int rightKey = resultKey(rightResult.columns(), rightKeyName, "right");

        KeyStats leftStats = keys(leftResult.rows(), leftKey);
        KeyStats rightStats = keys(rightResult.rows(), rightKey);
        Map<JoinKey, List<Integer>> rightIndex = new HashMap<>();
        for (int index = 0; index < rightStats.keys().size(); index++) {
            JoinKey key = rightStats.keys().get(index);
            if (key != null) {
                rightIndex.computeIfAbsent(key, ignored -> new ArrayList<>()).add(index);
            }
        }

        List<String> columns = outputColumns(leftResult.columns(), rightResult.columns());
        List<List<Object>> rows = new ArrayList<>(Math.min(limit, MAX_JOIN_ROWS));
        int matchedCount = 0;
        int leftUnmatchedCount = 0;
        int maxFanOut = 0;
        int totalOutput = 0;
        boolean outputTruncated = false;
        for (int leftIndex = 0; leftIndex < leftResult.rows().size(); leftIndex++) {
            JoinKey key = leftStats.keys().get(leftIndex);
            List<Integer> matches = key == null ? List.of() : rightIndex.getOrDefault(key, List.of());
            maxFanOut = Math.max(maxFanOut, matches.size());
            if (matches.size() > fanOutLimit) {
                throw ApiException.badRequest("join fan-out 超过 maxFanOut=" + fanOutLimit + "，已拒绝返回部分结果");
            }
            matchedCount += matches.size();
            if (matchedCount > MAX_JOIN_ROWS) {
                throw ApiException.badRequest("匹配行数超过安全上限 10000，请缩小数据或增加过滤条件");
            }
            if (matches.isEmpty()) {
                leftUnmatchedCount++;
                if ("LEFT".equals(joinType)) {
                    totalOutput++;
                    outputTruncated = outputTruncated || rows.size() >= limit;
                    if (rows.size() < limit) {
                        rows.add(joinRow(leftResult.rows().get(leftIndex), null, rightResult.columns().size()));
                    }
                }
            }
            else {
                totalOutput += matches.size();
                for (Integer rightIndexValue : matches) {
                    if (rows.size() < limit) {
                        rows.add(joinRow(leftResult.rows().get(leftIndex), rightResult.rows().get(rightIndexValue),
                                rightResult.columns().size()));
                    }
                    else {
                        outputTruncated = true;
                    }
                }
            }
        }
        if (totalOutput > MAX_JOIN_ROWS) {
            throw ApiException.badRequest("join 输出超过安全上限 10000，已拒绝返回部分结果");
        }
        outputTruncated = outputTruncated || totalOutput > limit;
        List<String> warnings = warnings(leftStats, rightStats, leftUnmatchedCount, leftResult.truncated(),
                rightResult.truncated(), outputTruncated, maxFanOut);
        List<SqlTrace> traces = List.of(leftResult.trace(), rightResult.trace());
        return new QueryView(traceId, joinType, leftKeyName, rightKeyName, List.copyOf(columns), List.copyOf(rows),
                leftResult.rows().size(), rightResult.rows().size(), matchedCount, rows.size(),
                leftStats.nullCount(), rightStats.nullCount(), leftStats.duplicateKeyCount(),
                rightStats.duplicateKeyCount(), leftStats.duplicateRowCount(), rightStats.duplicateRowCount(),
                leftUnmatchedCount, maxFanOut, fanOutLimit, leftResult.truncated(), rightResult.truncated(),
                outputTruncated, List.copyOf(warnings), traces);
    }

    private RegisteredDataset dataset(long id, CurrentUser user) {
        List<RegisteredDataset> found = jdbc.query(SELECT + "WHERE f.id=?", this::mapDataset, id);
        if (found.isEmpty() || (!user.isAdmin() && found.get(0).ownerId() != user.id())) {
            throw ApiException.notFound("融合数据集不存在或当前用户不可见");
        }
        return found.get(0);
    }

    private Datasource datasource(long id) {
        String sql = "SELECT id,name,db_type,jdbc_url,username,password_secret,enabled FROM datasource_config WHERE id=?";
        List<Datasource> found = jdbc.query(sql, (rs, rowNum) -> mapDatasource(rs), id);
        if (found.isEmpty()) {
            throw ApiException.badRequest("datasourceId 必须引用已注册数据源");
        }
        return found.get(0);
    }

    private List<RegisteredDataset> findAccessible(CurrentUser user, PageRequest page, int offset) {
        String sql = SELECT + accessWhere(user) + " ORDER BY f.id DESC";
        List<Object> args = new ArrayList<>(List.of(accessArgs(user)));
        if (page != null) {
            sql += " LIMIT ? OFFSET ?";
            args.add(page.size());
            args.add(offset);
        }
        return jdbc.query(sql, this::mapDataset, args.toArray());
    }

    private long countAccessible(CurrentUser user) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM fusion_dataset f " + accessWhere(user), Long.class,
                accessArgs(user));
        return total == null ? 0 : total;
    }

    private String accessWhere(CurrentUser user) {
        return user.isAdmin() ? "" : "WHERE f.owner_id=? ";
    }

    private Object[] accessArgs(CurrentUser user) {
        return user.isAdmin() ? new Object[0] : new Object[] { user.id() };
    }

    private RegisteredDataset mapDataset(ResultSet rs, int rowNum) throws SQLException {
        Datasource datasource = new Datasource(rs.getLong("datasource_id"), rs.getString("datasource_name"),
                rs.getString("db_type"), rs.getString("jdbc_url"), rs.getString("username"),
                rs.getString("password_secret"), rs.getBoolean("datasource_enabled"));
        return new RegisteredDataset(rs.getLong("id"), datasource, rs.getString("name"), rs.getString("sql_text"),
                rs.getLong("owner_id"), rs.getBoolean("enabled"), localDateTime(rs, "created_at"),
                localDateTime(rs, "updated_at"));
    }

    private Datasource mapDatasource(ResultSet rs) throws SQLException {
        return new Datasource(rs.getLong("id"), rs.getString("name"), rs.getString("db_type"),
                rs.getString("jdbc_url"), rs.getString("username"), rs.getString("password_secret"),
                rs.getBoolean("enabled"));
    }

    private LocalDateTime localDateTime(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column) == null ? null : rs.getTimestamp(column).toLocalDateTime();
    }

    private String keyName(String specific, String common) {
        String key = specific == null || specific.isBlank() ? common : specific;
        if (key == null || key.isBlank() || key.length() > 200 || key.indexOf('\0') >= 0) {
            throw ApiException.badRequest("joinKey 或 left/rightJoinKey 必须非空且不超过 200 字符");
        }
        return key.trim();
    }

    private int resultKey(List<String> columns, String key, String side) {
        int found = -1;
        for (int index = 0; index < columns.size(); index++) {
            if (columns.get(index).equalsIgnoreCase(key)) {
                if (found >= 0) {
                    throw ApiException.badRequest(side + " joinKey 在结果列中不唯一: " + key);
                }
                found = index;
            }
        }
        if (found < 0) {
            throw ApiException.badRequest(side + " joinKey 必须出现在结果列中: " + key);
        }
        return found;
    }

    private KeyStats keys(List<List<Object>> rows, int keyIndex) {
        Map<JoinKey, Integer> counts = new HashMap<>();
        List<JoinKey> keys = new ArrayList<>(rows.size());
        int nullCount = 0;
        for (List<Object> row : rows) {
            JoinKey key = JoinKey.of(row.get(keyIndex));
            keys.add(key);
            if (key == null) {
                nullCount++;
            }
            else {
                counts.merge(key, 1, Integer::sum);
            }
        }
        int duplicateKeys = (int) counts.values().stream().filter(count -> count > 1).count();
        int duplicateRows = counts.values().stream().filter(count -> count > 1).mapToInt(count -> count - 1).sum();
        return new KeyStats(Collections.unmodifiableList(keys), nullCount, duplicateKeys, duplicateRows);
    }

    private List<String> outputColumns(List<String> left, List<String> right) {
        List<String> columns = new ArrayList<>(left.size() + right.size());
        Map<String, String> used = new HashMap<>();
        for (String column : left) {
            columns.add(column);
            used.put(column.toLowerCase(Locale.ROOT), column);
        }
        for (String column : right) {
            String candidate = column;
            while (used.containsKey(candidate.toLowerCase(Locale.ROOT))) {
                candidate = "right." + candidate;
            }
            if (candidate.length() > 200) {
                throw ApiException.badRequest("左右结果列重名且自动别名过长，请使用明确别名");
            }
            columns.add(candidate);
            used.put(candidate.toLowerCase(Locale.ROOT), candidate);
        }
        return columns;
    }

    private List<Object> joinRow(List<Object> left, List<Object> right, int rightSize) {
        List<Object> row = new ArrayList<>(left.size() + rightSize);
        row.addAll(left);
        if (right == null) {
            row.addAll(Collections.nCopies(rightSize, null));
        }
        else {
            row.addAll(right);
        }
        return Collections.unmodifiableList(row);
    }

    private List<String> warnings(KeyStats left, KeyStats right, int unmatched, boolean leftTruncated,
            boolean rightTruncated, boolean outputTruncated, int maxFanOut) {
        List<String> warnings = new ArrayList<>();
        if (left.nullCount() > 0 || right.nullCount() > 0) {
            warnings.add("null join key 不参与匹配；left=" + left.nullCount() + ", right=" + right.nullCount());
        }
        if (left.duplicateRowCount() > 0 || right.duplicateRowCount() > 0) {
            warnings.add("重复 join key 已显式统计，并可能放大 join 行数");
        }
        if (unmatched > 0) {
            warnings.add("左侧未匹配行数（含 null key）=" + unmatched);
        }
        if (leftTruncated || rightTruncated) {
            warnings.add("至少一侧源结果发生截断；每侧最多 200 行或请求的更小 limit");
        }
        if (outputTruncated) {
            warnings.add("join 输出已按 limit 截断；matchedCount 统计截断前有界输入的匹配行数");
        }
        if (maxFanOut > 1) {
            warnings.add("观测到单条左行最大 fan-out=" + maxFanOut);
        }
        return warnings;
    }

    private void audit(String traceId, CurrentUser user, QueryRequest request, String sql, String status, int rows,
            long started, String error) {
        try {
            String question = "FUSION leftDatasetId=" + request.leftDatasetId() + ",rightDatasetId="
                    + request.rightDatasetId() + ",joinType=" + request.joinType();
            long duration = (System.nanoTime() - started) / 1_000_000;
            jdbc.update("INSERT INTO query_audit(trace_id,user_id,question,sql_text,status,row_count,duration_ms,"
                    + "model_provider,error_message) VALUES(?,?,?,?,?,?,?,?,?)", traceId, user.id(), question, sql,
                    status, rows, duration, "FUSION", error == null ? null : error.substring(0, Math.min(900, error.length())));
        }
        catch (RuntimeException auditError) {
            log.warn("Unable to persist fusion query audit traceId={}: {}", traceId, auditError.getMessage());
        }
    }

    record Datasource(long id, String name, String dbType, String jdbcUrl, String username, String passwordSecret,
            boolean enabled) {
    }

    record RegisteredDataset(long id, Datasource datasource, String name, String sqlText, long ownerId, boolean enabled,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
        DatasetView view() {
            return new DatasetView(id, datasource.id(), datasource.name(), datasource.dbType(), name, sqlText, ownerId,
                    enabled, name.toUpperCase(Locale.ROOT).startsWith("DEMO "), createdAt, updatedAt);
        }
    }

    private record KeyStats(List<JoinKey> keys, int nullCount, int duplicateKeyCount, int duplicateRowCount) {
    }

    private record JoinKey(String kind, Object value) {
        static JoinKey of(Object value) {
            if (value == null) {
                return null;
            }
            if (value instanceof Number number) {
                if (number instanceof Double doubleValue && !Double.isFinite(doubleValue)) {
                    return null;
                }
                if (number instanceof Float floatValue && !Float.isFinite(floatValue)) {
                    return null;
                }
                try {
                    BigDecimal decimal = number instanceof BigDecimal big ? big
                            : new BigDecimal(number.toString());
                    return new JoinKey("NUMBER", decimal.stripTrailingZeros());
                }
                catch (NumberFormatException ex) {
                    return new JoinKey("TEXT", number.toString());
                }
            }
            if (value instanceof byte[] bytes) {
                return new JoinKey("BINARY", Base64.getEncoder().encodeToString(bytes));
            }
            if (value instanceof String text) {
                return new JoinKey("TEXT", text);
            }
            return new JoinKey(value.getClass().getName(), Objects.toString(value));
        }
    }

    public record DatasetRequest(@NotNull Long datasourceId, @NotBlank @Size(max = 160) String name,
            @NotBlank @Size(max = 20_000) String sqlText, Boolean enabled) {
    }

    public record QueryRequest(@NotNull Long leftDatasetId, @NotNull Long rightDatasetId,
            @Size(max = 200) String joinKey, @Size(max = 200) String leftJoinKey,
            @Size(max = 200) String rightJoinKey, String joinType, @Min(1) @Max(200) Integer limit,
            @Min(1) @Max(10_000) Integer maxFanOut) {
    }

    public record DatasetView(long id, long datasourceId, String datasourceName, String dbType, String name,
            String sqlText, long ownerId, boolean enabled, boolean demo, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record OverviewView(long total, Map<String, Long> byType) {
    }

    public record QueryView(String traceId, String joinType, String leftJoinKey, String rightJoinKey,
            List<String> columns, List<List<Object>> rows, int leftCount, int rightCount, int matchedCount,
            int returnedCount, int leftNullKeyCount, int rightNullKeyCount, int leftDuplicateKeyCount,
            int rightDuplicateKeyCount, int leftDuplicateRowCount, int rightDuplicateRowCount, int leftUnmatchedCount,
            int maxFanOut, int fanOutLimit, boolean leftTruncated, boolean rightTruncated, boolean outputTruncated,
            List<String> warnings, List<SqlTrace> sqlTrace) {
    }
}
