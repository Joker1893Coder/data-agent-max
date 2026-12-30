/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.fusion;

import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.fusion.FusionService.RegisteredDataset;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveJdbcUrlValidator;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

/** Executes exactly one registered source. It never accepts or constructs a cross-source SQL statement. */
@Component
public class ExternalQueryExecutor implements AutoCloseable {

    public static final int MAX_ROWS = 200;

    public static final int TIMEOUT_SECONDS = 5;

    private static final int MAX_COLUMNS = 100;

    private static final int MAX_TEXT_LENGTH = 100_000;

    private static final Pattern URL_CREDENTIAL = Pattern.compile("(?i)(?:password|pwd)\\s*=");

    private static final Pattern UNSAFE_URL = Pattern.compile("(?i)(?:\\bINIT\\s*=|RUNSCRIPT|CREATE\\s+ALIAS|"
            + "allowMultiQueries\\s*=\\s*true|allowLoadLocalInfile\\s*=\\s*true|allowLocalInfile\\s*=\\s*true|"
            + "allowUrlInLocalInfile\\s*=\\s*true|autoDeserialize\\s*=\\s*true|queryInterceptors\\s*=|"
            + "statementInterceptors\\s*=|sessionVariables\\s*=|initSQL\\s*=)");

    private final FusionSqlGuard guard;

    private final SecretCipher cipher;

    private final ExecutorService connections;

    public ExternalQueryExecutor(FusionSqlGuard guard, SecretCipher cipher) {
        this.guard = guard;
        this.cipher = cipher;
        this.connections = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "fusion-jdbc-connect");
            thread.setDaemon(true);
            return thread;
        });
    }

    public SourceResult execute(RegisteredDataset dataset, String side, int requestedLimit) {
        int limit = Math.max(1, Math.min(requestedLimit, MAX_ROWS));
        // Revalidate persisted configuration on every execution: old rows are not trusted.
        String sql = guard.inspect(dataset.sqlText());
        validateDatasource(dataset.datasource().dbType(), dataset.datasource().jdbcUrl());
        if (!dataset.enabled() || !dataset.datasource().enabled()) {
            throw ApiException.badRequest("融合数据集或其数据源已停用");
        }
        String traceId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        try (Connection connection = connect(dataset.datasource())) {
            try {
                connection.setReadOnly(true);
            }
            catch (SQLException ex) {
                // HiveServer2 3.1 explicitly rejects JDBC read-only mode. Its path is
                // still read-only by the independent AST plus executeQuery-only gate.
                if (!"HIVE".equals(dataset.datasource().dbType())) {
                    throw ex;
                }
            }
            // H2 and Hive may not reflect read-only through isReadOnly(); the independent
            // AST gate and Statement.executeQuery remain mandatory defense in depth.
            try (Statement statement = connection.createStatement()) {
                statement.setQueryTimeout(TIMEOUT_SECONDS);
                statement.setFetchSize(Math.min(limit, 100));
                statement.setMaxRows(limit + 1);
                try (ResultSet resultSet = statement.executeQuery(sql)) {
                    ResultSetMetaData metadata = resultSet.getMetaData();
                    int count = metadata.getColumnCount();
                    if (count < 1 || count > MAX_COLUMNS) {
                        throw ApiException.badRequest("每个融合数据集必须返回 1 到 100 列");
                    }
                    List<String> columns = new ArrayList<>(count);
                    Set<String> unique = new HashSet<>();
                    for (int index = 1; index <= count; index++) {
                        String label = metadata.getColumnLabel(index);
                        if (label == null || label.isBlank() || label.length() > 200
                                || !unique.add(label.toLowerCase(Locale.ROOT))) {
                            throw ApiException.badRequest("结果列必须非空、不超过 200 字符且名称唯一，请使用明确别名");
                        }
                        columns.add(label);
                    }
                    List<List<Object>> rows = new ArrayList<>(limit);
                    while (rows.size() < limit && resultSet.next()) {
                        List<Object> row = new ArrayList<>(count);
                        for (int index = 1; index <= count; index++) {
                            row.add(normalize(resultSet.getObject(index)));
                        }
                        rows.add(Collections.unmodifiableList(row));
                    }
                    boolean truncated = resultSet.next();
                    long duration = Duration.ofNanos(System.nanoTime() - started).toMillis();
                    SqlTrace trace = new SqlTrace(traceId, side, dataset.id(), dataset.name(),
                            dataset.datasource().dbType(), sql, rows.size(), truncated, duration, true,
                            TIMEOUT_SECONDS, limit);
                    return new SourceResult(columns, List.copyOf(rows), truncated, trace);
                }
            }
        }
        catch (ApiException ex) {
            throw ex;
        }
        catch (SQLException ex) {
            throw ApiException.badRequest("融合数据集 " + side + " 查询失败或超过 5 秒，请检查已注册配置、SQL 与权限");
        }
    }

    /** Validates only an already-registered JDBC URL; no request can supply an endpoint. */
    public void validateDatasource(String dbType, String jdbcUrl) {
        if (dbType == null || jdbcUrl == null || jdbcUrl.length() > 1000 || URL_CREDENTIAL.matcher(jdbcUrl).find()
                || UNSAFE_URL.matcher(jdbcUrl).find()) {
            throw ApiException.badRequest("数据源类型或 JDBC URL 包含不允许的凭据、初始化或高风险参数");
        }
        String prefix = switch (dbType.toUpperCase(Locale.ROOT)) {
            case "H2" -> "jdbc:h2:";
            case "MYSQL" -> "jdbc:mysql:";
            case "POSTGRESQL" -> "jdbc:postgresql:";
            case "HIVE" -> "jdbc:hive2://";
            default -> throw ApiException.badRequest("融合仅支持 H2、MySQL、PostgreSQL、Hive JDBC 数据源");
        };
        if (!jdbcUrl.startsWith(prefix) || !dbType.equals(dbType.toUpperCase(Locale.ROOT))) {
            throw ApiException.badRequest("JDBC URL 与数据源类型不匹配");
        }
        if (jdbcUrl.chars().anyMatch(ch -> Character.isISOControl(ch) || ch == '\0')) {
            throw ApiException.badRequest("JDBC URL 不得包含控制字符");
        }
        if ("HIVE".equals(dbType)) {
            HiveJdbcUrlValidator.validate(jdbcUrl);
        }
    }

    private Connection connect(FusionService.Datasource datasource) {
        Properties properties = new Properties();
        if (datasource.username() != null && !datasource.username().isBlank()) {
            properties.setProperty("user", datasource.username());
        }
        try {
            if (datasource.passwordSecret() != null && !datasource.passwordSecret().isBlank()) {
                properties.setProperty("password", cipher.decrypt(datasource.passwordSecret()));
            }
        }
        catch (RuntimeException ex) {
            throw ApiException.badRequest("数据源凭据无法读取，请由管理员修复已注册配置");
        }
        switch (datasource.dbType()) {
            case "MYSQL" -> {
                properties.setProperty("connectTimeout", "5000");
                properties.setProperty("socketTimeout", "5000");
                properties.setProperty("allowMultiQueries", "false");
            }
            case "POSTGRESQL" -> {
                properties.setProperty("connectTimeout", "5");
                properties.setProperty("socketTimeout", "5");
            }
            default -> {
            }
        }
        AtomicBoolean abandoned = new AtomicBoolean();
        AtomicReference<Connection> opened = new AtomicReference<>();
        Future<Connection> future = connections.submit(() -> {
            Connection connection = DriverManager.getConnection(datasource.jdbcUrl(), properties);
            opened.set(connection);
            if (abandoned.get()) {
                connection.close();
                return null;
            }
            return connection;
        });
        try {
            Connection connection = future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (connection == null) {
                throw ApiException.badRequest("数据源连接已取消");
            }
            return connection;
        }
        catch (TimeoutException ex) {
            abandon(future, abandoned, opened);
            throw ApiException.badRequest("数据源连接超过 5 秒，已取消查询");
        }
        catch (InterruptedException ex) {
            abandon(future, abandoned, opened);
            Thread.currentThread().interrupt();
            throw ApiException.badRequest("数据源连接已中断");
        }
        catch (ExecutionException ex) {
            throw ApiException.badRequest("数据源连接失败，请检查已注册配置；未向查询接口传入任意 endpoint");
        }
    }

    private void abandon(Future<Connection> future, AtomicBoolean abandoned, AtomicReference<Connection> opened) {
        abandoned.set(true);
        future.cancel(true);
        Connection connection = opened.getAndSet(null);
        if (connection != null) {
            try {
                connection.close();
            }
            catch (SQLException ignored) {
                // Best-effort cleanup after a timed-out driver call.
            }
        }
    }

    private Object normalize(Object value) throws SQLException {
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof BigDecimal
                || value instanceof java.time.temporal.TemporalAccessor) {
            if (value instanceof String text && text.length() > MAX_TEXT_LENGTH) {
                return text.substring(0, MAX_TEXT_LENGTH);
            }
            return value;
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        if (value instanceof java.sql.Time time) {
            return time.toLocalTime();
        }
        if (value instanceof Double number && !Double.isFinite(number)) {
            return null;
        }
        if (value instanceof Float number && !Float.isFinite(number)) {
            return null;
        }
        if (value instanceof Number number) {
            return number;
        }
        if (value instanceof byte[] bytes) {
            return java.util.HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, 50_000));
        }
        if (value instanceof Clob clob) {
            return clob.getSubString(1, (int) Math.min(clob.length(), MAX_TEXT_LENGTH));
        }
        if (value instanceof Blob blob) {
            return "[BINARY " + blob.length() + " bytes]";
        }
        if (value instanceof SQLXML xml) {
            String text = xml.getString();
            return text.length() > MAX_TEXT_LENGTH ? text.substring(0, MAX_TEXT_LENGTH) : text;
        }
        String text = value.toString();
        return text.length() > MAX_TEXT_LENGTH ? text.substring(0, MAX_TEXT_LENGTH) : text;
    }

    @Override
    @PreDestroy
    public void close() {
        connections.shutdownNow();
    }

    public record SourceResult(List<String> columns, List<List<Object>> rows, boolean truncated, SqlTrace trace) {
    }

    public record SqlTrace(String traceId, String side, long datasetId, String datasetName, String dbType, String sql,
            int rowCount, boolean truncated, long durationMs, boolean readOnly, int timeoutSeconds, int rowCap) {
    }
}
