/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.query;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class QueryExecutionService {

    private static final Logger log = LoggerFactory.getLogger(QueryExecutionService.class);

    private final JdbcTemplate jdbc;
    private final QueryGuard guard;
    private final long cacheSeconds;
    private final int maxRows;
    private final int timeoutSeconds;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public QueryExecutionService(JdbcTemplate jdbc, QueryGuard guard,
            @Value("${max.query.cache-seconds:60}") long cacheSeconds,
            @Value("${max.query.max-rows:1000}") int maxRows,
            @Value("${max.query.timeout-seconds:8}") int timeoutSeconds) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.cacheSeconds = cacheSeconds;
        this.maxRows = Math.min(maxRows, QueryGuard.MAX_ROWS);
        this.timeoutSeconds = timeoutSeconds;
    }

    public QueryResult execute(String sql, CurrentUser user, String question, String provider) {
        return execute(sql, user, question, provider, maxRows);
    }

    public QueryResult execute(String sql, CurrentUser user, String question, String provider, int requestedLimit) {
        int effectiveRows = Math.max(1, Math.min(requestedLimit, maxRows));
        String traceId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        String key = user.id() + "|" + user.regionScope() + "|" + effectiveRows + "|" + sql.trim();
        if (cacheSeconds > 0) {
            CacheEntry cached = cache.get(key);
            if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
                QueryResult value = cached.result();
                long elapsed = (System.nanoTime() - started) / 1_000_000;
                QueryResult result = new QueryResult(traceId, value.sql(), value.columns(), value.rows(), value.rowCount(),
                        value.totalRows(), value.chart(), elapsed, true);
                audit(traceId, user.id(), question, sql, "SUCCESS", result.rowCount(), elapsed, provider, "CACHE_HIT");
                return result;
            }
            cache.entrySet().removeIf(e -> e.getValue().expiresAt() <= System.currentTimeMillis());
        }
        try {
            String safeSql = guard.applyPolicy(sql, user, effectiveRows);
            QueryResult result = jdbc.execute((ConnectionCallback<QueryResult>) connection -> {
                boolean oldReadOnly = connection.isReadOnly();
                try {
                    connection.setReadOnly(true);
                    try (Statement statement = connection.createStatement()) {
                        statement.setQueryTimeout(timeoutSeconds);
                        statement.setMaxRows(effectiveRows + 1);
                        statement.setFetchSize(Math.min(effectiveRows, 500));
                        long queryStarted = System.nanoTime();
                        try (ResultSet rs = statement.executeQuery(safeSql)) {
                            ResultSetMetaData metadata = rs.getMetaData();
                            int columnCount = metadata.getColumnCount();
                            if (columnCount > 100) {
                                throw new QueryGuard.SqlPolicyException("查询结果最多允许 100 列");
                            }
                            List<String> columns = new ArrayList<>(columnCount);
                            for (int i = 1; i <= columnCount; i++) {
                                columns.add(metadata.getColumnLabel(i));
                            }
                            List<List<Object>> rows = new ArrayList<>();
                            while (rows.size() < effectiveRows && rs.next()) {
                                List<Object> row = new ArrayList<>(columnCount);
                                for (int i = 1; i <= columnCount; i++) {
                                    row.add(normalize(rs.getObject(i)));
                                }
                                rows.add(row);
                            }
                            boolean truncated = rs.next();
                            ChartSpec chart = suggestChart(columns, rows);
                            long elapsed = (System.nanoTime() - queryStarted) / 1_000_000;
                            return new QueryResult(traceId, sql, List.copyOf(columns), List.copyOf(rows), rows.size(),
                                    truncated ? effectiveRows + 1 : rows.size(), chart, elapsed, false);
                        }
                    }
                }
                finally {
                    connection.setReadOnly(oldReadOnly);
                }
            });
            if (result == null) {
                throw new IllegalStateException("查询执行器没有返回结果");
            }
            audit(traceId, user.id(), question, sql, "SUCCESS", result.rowCount(), result.executionMs(), provider, null);
            if (cacheSeconds > 0) {
                if (cache.size() >= 512) {
                    cache.clear();
                }
                cache.put(key, new CacheEntry(result, System.currentTimeMillis() + cacheSeconds * 1000));
            }
            return result;
        }
        catch (RuntimeException ex) {
            long elapsed = (System.nanoTime() - started) / 1_000_000;
            String safeMessage = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            audit(traceId, user.id(), question, sql, "FAILED", 0, elapsed, provider,
                    safeMessage.substring(0, Math.min(900, safeMessage.length())));
            throw ex;
        }
    }

    public QueryGuard.Inspection explain(String sql) {
        return guard.inspect(sql);
    }

    public void recordFailure(CurrentUser user, String question, String sql, String provider, String message) {
        audit(UUID.randomUUID().toString(), user.id(), question, sql, "FAILED", 0, 0, provider, message);
    }

    private Object normalize(Object value) {
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        if (value instanceof java.sql.Time time) {
            return time.toLocalTime();
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros();
        }
        if (value instanceof Double number && !Double.isFinite(number)) {
            return null;
        }
        if (value instanceof String text && text.length() > 100_000) {
            return text.substring(0, 100_000);
        }
        return value;
    }

    private ChartSpec suggestChart(List<String> columns, List<List<Object>> rows) {
        if (columns.size() < 2 || rows.isEmpty()) {
            return new ChartSpec("TABLE", columns.isEmpty() ? "" : columns.get(0),
                    columns.size() > 1 ? columns.get(1) : "", "查询结果");
        }
        boolean numeric = rows.stream().limit(20).allMatch(row -> row.get(1) instanceof Number);
        if (!numeric) {
            return new ChartSpec("TABLE", columns.get(0), columns.get(1), "查询结果");
        }
        String first = columns.get(0).toLowerCase();
        String type = first.contains("month") || first.contains("date") || first.contains("day") ? "LINE" : "BAR";
        if (rows.size() <= 8 && (first.contains("channel") || first.contains("region") || first.contains("segment"))) {
            type = "DONUT";
        }
        return new ChartSpec(type, columns.get(0), columns.get(1), columns.get(1));
    }

    private void audit(String traceId, Long userId, String question, String sql, String status, int rows, long duration,
            String provider, String error) {
        try {
            jdbc.update("INSERT INTO query_audit(trace_id,user_id,question,sql_text,status,row_count,duration_ms,"
                    + "model_provider,error_message) VALUES(?,?,?,?,?,?,?,?,?)", traceId, userId, question, sql,
                    status, rows, duration, provider, error);
        }
        catch (RuntimeException auditError) {
            log.warn("Unable to persist query audit traceId={}: {}", traceId, auditError.getMessage());
        }
    }

    private record CacheEntry(QueryResult result, long expiresAt) {
    }

    public record QueryResult(String traceId, String sql, List<String> columns, List<List<Object>> rows, int rowCount,
            int totalRows, ChartSpec chart, long executionMs, boolean cached) {
    }

    public record ChartSpec(String type, String x, String y, String title) {
    }
}
