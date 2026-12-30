/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.governance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Validates physical assets and executes only fixed quality SQL templates.
 * Identifiers are never accepted as SQL: they must resolve through the local
 * asset map or imported Hive metadata. All scalar values are JDBC parameters.
 */
@Component
public class QualityTemplateExecutor {

    private static final int QUERY_TIMEOUT_SECONDS = 30;

    private static final Map<String, Set<String>> LOCAL_ASSETS = Map.of(
            "customer", Set.of("id", "customer_code", "name", "segment", "region", "city", "lifetime_value",
                    "created_at"),
            "product", Set.of("id", "sku", "name", "category", "brand", "unit_price", "cost", "active"),
            "sales_order", Set.of("id", "order_no", "customer_id", "order_date", "region", "channel", "status",
                    "payment_method", "currency", "gross_amount", "discount_amount", "net_amount", "quantity",
                    "salesperson"),
            "order_item", Set.of("id", "order_id", "product_id", "quantity", "unit_price", "discount", "net_amount"),
            "marketing_campaign", Set.of("id", "name", "channel", "start_date", "end_date", "budget", "spend",
                    "impressions", "clicks", "conversions"),
            "daily_metric", Set.of("id", "metric_date", "metric_code", "dimension", "metric_value", "target_value"),
            "semantic_metric", Set.of("id", "code", "name", "description", "expression", "dimensions", "unit", "owner",
                    "enabled", "created_at"),
            "query_example", Set.of("id", "question", "sql_text", "tags", "verified", "usage_count", "created_at"));

    private final JdbcTemplate jdbc;

    private final SecretCipher cipher;

    private final ObjectMapper objectMapper;

    private final String localUrl;

    private final String localUsername;

    private final String localPassword;

    public QualityTemplateExecutor(JdbcTemplate jdbc, SecretCipher cipher, ObjectMapper objectMapper,
            @Value("${spring.datasource.url}") String localUrl,
            @Value("${spring.datasource.username:sa}") String localUsername,
            @Value("${spring.datasource.password:}") String localPassword) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.objectMapper = objectMapper;
        this.localUrl = localUrl;
        this.localUsername = localUsername;
        this.localPassword = localPassword;
    }

    /** Returns the canonical, non-executable JSON parameter document. */
    public String validate(Long datasourceId, String databaseName, String tableName, String ruleType,
            String expression, BigDecimal threshold) {
        QualityRuleType type = QualityRuleType.from(ruleType);
        validateThreshold(type, threshold);
        Target target = resolveTarget(datasourceId, databaseName, tableName);
        String column = parameterColumn(type, expression);
        if (column != null && !target.columns().contains(column.toLowerCase(Locale.ROOT))) {
            throw ApiException.badRequest("字段未映射到该数据资产，已拒绝执行");
        }
        return column == null ? "{}" : "{\"column\":\"" + column + "\"}";
    }

    public Measurement execute(Map<String, Object> rule) {
        Long datasourceId = rule.get("datasourceId") == null ? null : ((Number) rule.get("datasourceId")).longValue();
        String database = string(rule.get("databaseName"));
        String table = string(rule.get("tableName"));
        QualityRuleType type = QualityRuleType.from(string(rule.get("ruleType")));
        String expression = string(rule.get("expression"));
        BigDecimal threshold = decimal(rule.get("thresholdValue"));
        validate(datasourceId, database, table, type.name(), expression, threshold);
        Target target = resolveTarget(datasourceId, database, table);
        String column = parameterColumn(type, expression);
        String relation = relation(target);
        String field = column == null ? null : quote(column, target.hive());
        return switch (type) {
            case NULL_RATIO -> nullRatio(target, relation, field);
            case DUPLICATE_KEY -> scalar(target, "SELECT COUNT(*) FROM (SELECT " + field + " FROM " + relation
                    + " GROUP BY " + field + " HAVING COUNT(*) > ?) quality_duplicates", List.of(1));
            case NEGATIVE_AMOUNT -> scalar(target, "SELECT COUNT(*) FROM " + relation + " WHERE " + field + " < ?",
                    List.of(BigDecimal.ZERO));
            case FRESHNESS -> freshness(target, relation, field);
            case ROW_COUNT -> scalar(target, "SELECT COUNT(*) FROM " + relation, List.of());
        };
    }

    public boolean passes(QualityRuleType type, BigDecimal actual, BigDecimal threshold) {
        if (actual == null) {
            return false;
        }
        return type == QualityRuleType.ROW_COUNT ? actual.compareTo(threshold) >= 0 : actual.compareTo(threshold) <= 0;
    }

    private Measurement nullRatio(Target target, String relation, String field) {
        return query(target, "SELECT COUNT(*), COUNT(" + field + ") FROM " + relation, List.of(), rs -> {
            BigDecimal rows = decimal(rs.getObject(1));
            if (rows == null || rows.signum() == 0) {
                return new Measurement(null, "空表没有可评估的记录，不能判定为通过");
            }
            BigDecimal nonNull = decimal(rs.getObject(2));
            BigDecimal ratio = rows.subtract(nonNull).multiply(BigDecimal.valueOf(100)).divide(rows, 4,
                    RoundingMode.HALF_UP);
            return new Measurement(ratio, "总行数 " + rows + "，非空行数 " + nonNull);
        });
    }

    private Measurement freshness(Target target, String relation, String field) {
        return query(target, "SELECT MAX(" + field + ") FROM " + relation, List.of(), rs -> {
            Object value = rs.getObject(1);
            if (value == null) {
                return new Measurement(null, "没有时间戳，无法证明数据新鲜度");
            }
            Instant latest = toInstant(value);
            long millis = Math.max(0, Duration.between(latest, Instant.now()).toMillis());
            BigDecimal hours = BigDecimal.valueOf(millis).divide(BigDecimal.valueOf(3_600_000), 4,
                    RoundingMode.HALF_UP);
            return new Measurement(hours, "最新数据时间 " + latest);
        });
    }

    private Measurement scalar(Target target, String sql, List<Object> parameters) {
        return query(target, sql, parameters, rs -> new Measurement(decimal(rs.getObject(1)), null));
    }

    private Measurement query(Target target, String sql, List<Object> parameters, RowMeasurement measurement) {
        if (target.local()) {
            return this.jdbc.execute((ConnectionCallback<Measurement>) connection -> query(connection, sql, parameters,
                    measurement));
        }
        Map<String, Object> datasource = target.datasource();
        String password = datasource.get("password_secret") == null ? null
                : this.cipher.decrypt(string(datasource.get("password_secret")));
        try (Connection connection = DriverManager.getConnection(string(datasource.get("jdbc_url")),
                string(datasource.get("username")), password)) {
            connection.setReadOnly(true);
            return query(connection, sql, parameters, measurement);
        }
        catch (SQLException exception) {
            throw ApiException.badRequest("质量模板查询失败，请检查数据资产连接与权限");
        }
    }

    private Measurement query(Connection connection, String sql, List<Object> parameters, RowMeasurement measurement)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.setMaxRows(1);
            for (int i = 0; i < parameters.size(); i++) {
                statement.setObject(i + 1, parameters.get(i));
            }
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw ApiException.badRequest("质量模板未返回结果");
                }
                return measurement.read(rs);
            }
        }
    }

    private Target resolveTarget(Long datasourceId, String databaseName, String tableName) {
        String database = identifier(databaseName, "数据库");
        String table = identifier(tableName, "表").toLowerCase(Locale.ROOT);
        Map<String, Object> datasource = datasource(datasourceId);
        boolean local = datasource == null || isLocalDatasource(datasource);
        if (local) {
            if (!"public".equalsIgnoreCase(database) || !LOCAL_ASSETS.containsKey(table)) {
                throw ApiException.badRequest("表未映射到内置数仓资产，已拒绝执行");
            }
            return new Target(true, false, database, table, LOCAL_ASSETS.get(table), datasource);
        }
        List<Map<String, Object>> assets = this.jdbc.queryForList("SELECT columns_json FROM hive_table_asset "
                + "WHERE datasource_id=? AND LOWER(database_name)=LOWER(?) AND LOWER(table_name)=LOWER(?)",
                datasourceId, database, table);
        if (assets.size() != 1) {
            throw ApiException.badRequest("表未映射到已同步的数据湖资产，已拒绝执行");
        }
        Set<String> columns = parseColumns(string(assets.get(0).get("columns_json")));
        return new Target(false, "HIVE".equals(string(datasource.get("db_type"))), database, table, columns,
                datasource);
    }

    private Map<String, Object> datasource(Long id) {
        if (id == null) {
            return null;
        }
        List<Map<String, Object>> rows = this.jdbc.queryForList("SELECT * FROM datasource_config WHERE id=?", id);
        if (rows.isEmpty()) {
            throw ApiException.badRequest("质量规则引用的数据源不存在");
        }
        Map<String, Object> datasource = rows.get(0);
        if (!Boolean.TRUE.equals(datasource.get("enabled"))) {
            throw ApiException.badRequest("质量规则引用的数据源已停用");
        }
        return datasource;
    }

    private boolean isLocalDatasource(Map<String, Object> datasource) {
        return "H2".equals(string(datasource.get("db_type"))) && this.localUrl.equals(datasource.get("jdbc_url"));
    }

    private Set<String> parseColumns(String json) {
        try {
            JsonNode root = this.objectMapper.readTree(json);
            JsonNode columns = root.isArray() ? root : root.path("columns");
            if (!columns.isArray()) {
                throw ApiException.badRequest("数据湖资产字段映射无效");
            }
            java.util.Set<String> names = new java.util.HashSet<>();
            for (JsonNode column : columns) {
                String name = column.isTextual() ? column.asText() : column.path("name").asText();
                if (name.isBlank()) {
                    name = column.path("columnName").asText();
                }
                String valid = identifier(name, "字段");
                names.add(valid.toLowerCase(Locale.ROOT));
            }
            return Set.copyOf(names);
        }
        catch (ApiException exception) {
            throw exception;
        }
        catch (Exception exception) {
            throw ApiException.badRequest("数据湖资产字段映射无效");
        }
    }

    private String parameterColumn(QualityRuleType type, String expression) {
        String value = expression == null ? "" : expression.trim();
        if (type == QualityRuleType.ROW_COUNT) {
            if (value.isEmpty() || value.equals("{}") || value.equals("*") || value.matches("minRows=[0-9]+")) {
                return null;
            }
            throw ApiException.badRequest("ROW_COUNT 模板只接受 minRows 数字或空参数，阈值由 thresholdValue 决定");
        }
        if (value.isEmpty()) {
            throw ApiException.badRequest("该质量模板必须绑定一个已映射字段");
        }
        if (value.matches("column=[A-Za-z_][A-Za-z0-9_]*(?:&max(?:Days|Hours)=[0-9]+)?")) {
            return value.substring("column=".length()).split("&")[0];
        }
        String column = value;
        if (value.startsWith("{")) {
            try {
                JsonNode node = this.objectMapper.readTree(value);
                Iterator<String> names = node.fieldNames();
                while (names.hasNext()) {
                    if (!"column".equals(names.next())) {
                        throw ApiException.badRequest("质量模板只允许 column 参数");
                    }
                }
                column = node.path("column").asText();
            }
            catch (ApiException exception) {
                throw exception;
            }
            catch (Exception exception) {
                throw ApiException.badRequest("质量模板参数必须是合法 JSON");
            }
        }
        return identifier(column, "字段");
    }

    private void validateThreshold(QualityRuleType type, BigDecimal threshold) {
        if (threshold == null || threshold.signum() < 0) {
            throw ApiException.badRequest("质量阈值不能为空且不能为负数");
        }
        if (type == QualityRuleType.NULL_RATIO && threshold.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ApiException.badRequest("空值率阈值必须在 0 到 100 之间");
        }
    }

    private String relation(Target target) {
        if (target.local()) {
            return quote(target.table(), false);
        }
        return quote(target.database(), target.hive()) + "." + quote(target.table(), target.hive());
    }

    private String identifier(String value, String label) {
        String cleaned = value == null ? "" : value.trim();
        if (!cleaned.matches("[A-Za-z_][A-Za-z0-9_]{0,199}")) {
            throw ApiException.badRequest(label + "标识不合法，只允许已映射的简单标识符");
        }
        return cleaned;
    }

    private String quote(String identifier, boolean hive) {
        return hive ? "`" + identifier + "`" : "\"" + identifier + "\"";
    }

    private Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().atStartOfDay(ZoneId.systemDefault()).toInstant();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.atZone(ZoneId.systemDefault()).toInstant();
        }
        if (value instanceof LocalDate date) {
            return date.atStartOfDay(ZoneId.systemDefault()).toInstant();
        }
        String text = string(value).trim();
        try {
            return Instant.parse(text);
        }
        catch (DateTimeParseException ignored) {
            // Try common warehouse timestamp representations below.
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        }
        catch (DateTimeParseException ignored) {
            // Try local timestamp representations below.
        }
        for (DateTimeFormatter formatter : List.of(DateTimeFormatter.ISO_LOCAL_DATE_TIME,
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"), DateTimeFormatter.ISO_LOCAL_DATE)) {
            try {
                if (formatter == DateTimeFormatter.ISO_LOCAL_DATE) {
                    return LocalDate.parse(text, formatter).atStartOfDay(ZoneId.systemDefault()).toInstant();
                }
                return LocalDateTime.parse(text, formatter).atZone(ZoneId.systemDefault()).toInstant();
            }
            catch (DateTimeParseException ignored) {
                // Continue through the small fixed parser allow-list.
            }
        }
        throw ApiException.badRequest("新鲜度字段不是可识别的时间类型");
    }

    private BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return new BigDecimal(value.toString());
    }

    private String string(Object value) {
        return value == null ? null : value.toString();
    }

    @FunctionalInterface
    private interface RowMeasurement {
        Measurement read(ResultSet rs) throws SQLException;
    }

    private record Target(boolean local, boolean hive, String database, String table, Set<String> columns,
            Map<String, Object> datasource) {
    }

    public record Measurement(BigDecimal actualValue, String detail) {
    }
}
