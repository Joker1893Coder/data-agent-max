/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveConnectionDetails;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveJdbcClient;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveJdbcUrlValidator;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveMetadata;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveMetadataReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads only JDBC metadata; never accepts or executes user-provided SQL. */
@Component
public class JdbcModelMetadataReader implements ModelMetadataReader {

    private static final int MAX_TABLES = 100;

    private static final int MAX_COLUMNS = 500;

    private final JdbcTemplate jdbc;

    private final SecretCipher cipher;

    private final HiveMetadataReader hiveMetadataReader;

    public JdbcModelMetadataReader(JdbcTemplate jdbc, SecretCipher cipher, HiveMetadataReader hiveMetadataReader) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.hiveMetadataReader = hiveMetadataReader;
    }

    @Override
    public SourceSnapshot read(ModelProject project) {
        if (project.sourceDatasourceId() == null) {
            throw ApiException.badRequest("项目未配置真实来源数据源，不能自动设计");
        }
        StoredDatasource datasource = datasource(project.sourceDatasourceId());
        if (!datasource.enabled()) {
            throw ApiException.badRequest("来源数据源已停用");
        }
        if (datasource.jdbcUrl().toLowerCase(Locale.ROOT).contains(".invalid")
                || "DEMO".equals(datasource.lastTestStatus())) {
            throw ApiException.badRequest("DEMO 数据源不代表真实连接，不能用于自动设计");
        }
        try {
            if ("HIVE".equals(datasource.dbType())) {
                return hive(datasource, project.sourceSchema());
            }
            if (!Set.of("H2", "POSTGRESQL").contains(datasource.dbType())) {
                throw ApiException.badRequest("自动设计仅支持真实 H2、POSTGRESQL、HIVE 元数据");
            }
            validateJdbcUrl(datasource);
            return jdbcMetadata(datasource, project.sourceSchema());
        }
        catch (ApiException exception) {
            throw exception;
        }
        catch (Exception exception) {
            String secret = decrypt(datasource.passwordSecret());
            String message = exception instanceof HiveJdbcClient.HiveJdbcException
                    ? HiveJdbcClient.safeMessage(exception, secret) : safeMessage(exception, secret);
            throw ApiException.badRequest("读取真实来源元数据失败: " + message);
        }
    }

    private SourceSnapshot jdbcMetadata(StoredDatasource datasource, String requestedSchema) throws SQLException {
        String password = decrypt(datasource.passwordSecret());
        Properties properties = new Properties();
        properties.setProperty("user", datasource.username() == null ? "" : datasource.username());
        properties.setProperty("password", password);
        if ("POSTGRESQL".equals(datasource.dbType())) {
            properties.setProperty("loginTimeout", "10");
            properties.setProperty("connectTimeout", "10");
            properties.setProperty("socketTimeout", "15");
        }
        try (Connection connection = DriverManager.getConnection(datasource.jdbcUrl(), properties)) {
            connection.setReadOnly(true);
            if ("POSTGRESQL".equals(datasource.dbType())) {
                connection.setNetworkTimeout(Runnable::run, 15_000);
            }
            if (!connection.isValid(5)) {
                throw new SQLException("JDBC 连接无效");
            }
            DatabaseMetaData metadata = connection.getMetaData();
            String schema = requestedSchema == null || requestedSchema.isBlank() ? null
                    : ModelIdentifiers.identifier(requestedSchema, "来源 schema");
            List<SourceTable> tables = new ArrayList<>();
            List<String> assumptions = new ArrayList<>();
            assumptions.add("元数据通过 " + metadata.getDatabaseProductName() + " DatabaseMetaData 实际读取；未执行来源表 SQL");
            try (ResultSet result = metadata.getTables(null, null, "%", null)) {
                while (result.next()) {
                    String tableSchema = result.getString("TABLE_SCHEM");
                    String tableName = result.getString("TABLE_NAME");
                    String tableType = result.getString("TABLE_TYPE");
                    if (systemSchema(tableSchema) || !(tableType == null || "TABLE".equalsIgnoreCase(tableType)
                            || "BASE TABLE".equalsIgnoreCase(tableType))
                            || (schema != null && !schema.equalsIgnoreCase(tableSchema))) {
                        continue;
                    }
                    if (!ModelIdentifiers.isIdentifier(tableName)
                            || (tableSchema != null && !ModelIdentifiers.isIdentifier(tableSchema))) {
                        assumptions.add("跳过不符合安全标识符白名单的来源表: " + safe(tableSchema) + "." + safe(tableName));
                        continue;
                    }
                    if (tables.size() >= MAX_TABLES) {
                        assumptions.add("来源表超过 " + MAX_TABLES + "，仅处理前 " + MAX_TABLES + " 张表");
                        break;
                    }
                    tables.add(table(metadata, tableSchema, tableName, assumptions));
                }
            }
            if (tables.isEmpty()) {
                throw ApiException.badRequest("真实来源元数据中没有可自动设计的表");
            }
            return new SourceSnapshot(tables, assumptions);
        }
    }

    private SourceTable table(DatabaseMetaData metadata, String schema, String table, List<String> assumptions)
            throws SQLException {
        Set<String> primaryKeys = new HashSet<>();
        try (ResultSet keys = metadata.getPrimaryKeys(null, schema, table)) {
            while (keys.next()) {
                primaryKeys.add(normalize(keys.getString("COLUMN_NAME")));
            }
        }
        List<SourceColumn> columns = new ArrayList<>();
        try (ResultSet result = metadata.getColumns(null, schema, table, "%")) {
            while (result.next()) {
                if (columns.size() >= MAX_COLUMNS) {
                    assumptions.add(table + " 字段超过 " + MAX_COLUMNS + "，其余字段未导入");
                    break;
                }
                String name = result.getString("COLUMN_NAME");
                if (!ModelIdentifiers.isIdentifier(name)) {
                    assumptions.add(table + " 中字段 " + safe(name) + " 不符合白名单，已跳过");
                    continue;
                }
                String sourceType = result.getString("TYPE_NAME");
                String type = canonicalType(sourceType, result.getInt("COLUMN_SIZE"),
                        result.getInt("DECIMAL_DIGITS"));
                if (!type.equalsIgnoreCase(sourceType)) {
                    assumptions.add(table + "." + name + " 类型 " + safe(sourceType) + " 规范化为 " + type);
                }
                boolean nullable = result.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                columns.add(new SourceColumn(name, type, nullable, primaryKeys.contains(normalize(name))));
            }
        }
        if (columns.isEmpty()) {
            throw ApiException.badRequest("来源表没有可导入字段: " + table);
        }
        return new SourceTable(schema, table, columns);
    }

    private SourceSnapshot hive(StoredDatasource datasource, String requestedSchema) {
        HiveJdbcUrlValidator.validate(datasource.jdbcUrl());
        HiveConnectionDetails details = new HiveConnectionDetails(datasource.id(), datasource.jdbcUrl(),
                datasource.username(), decrypt(datasource.passwordSecret()), false);
        HiveMetadata.Snapshot snapshot = hiveMetadataReader.read(details);
        List<SourceTable> tables = new ArrayList<>();
        List<String> assumptions = new ArrayList<>(snapshot.warnings());
        assumptions.add("元数据通过 HiveServer2 DatabaseMetaData/DESCRIBE FORMATTED 实际读取");
        for (HiveMetadata.Table table : snapshot.tables()) {
            if (requestedSchema != null && !requestedSchema.isBlank() && !requestedSchema.equals(table.databaseName())) {
                continue;
            }
            if (!ModelIdentifiers.isIdentifier(table.tableName()) || !ModelIdentifiers.isIdentifier(table.databaseName())) {
                assumptions.add("跳过不符合安全标识符白名单的 Hive 表: " + safe(table.databaseName()) + "."
                        + safe(table.tableName()));
                continue;
            }
            if (tables.size() >= MAX_TABLES) {
                assumptions.add("Hive 表超过 " + MAX_TABLES + "，仅处理前 " + MAX_TABLES + " 张表");
                break;
            }
            List<SourceColumn> columns = new ArrayList<>();
            for (HiveMetadata.Column column : table.columns()) {
                if (columns.size() >= MAX_COLUMNS) {
                    assumptions.add(table.tableName() + " 字段超过 " + MAX_COLUMNS + "，其余字段未导入");
                    break;
                }
                if (!ModelIdentifiers.isIdentifier(column.name())) {
                    assumptions.add(table.tableName() + " 中字段 " + safe(column.name()) + " 不符合白名单，已跳过");
                    continue;
                }
                String type = canonicalType(column.type(), 0, 0);
                if (!type.equalsIgnoreCase(column.type())) {
                    assumptions.add(table.tableName() + "." + column.name() + " 类型 " + safe(column.type())
                            + " 规范化为 " + type);
                }
                // Hive metadata has no reliable primary-key constraint in this reader.
                columns.add(new SourceColumn(column.name(), type, column.nullable(), false));
            }
            if (!columns.isEmpty()) {
                tables.add(new SourceTable(table.databaseName(), table.tableName(), columns));
            }
        }
        if (tables.isEmpty()) {
            throw ApiException.badRequest("真实 Hive 元数据中没有可自动设计的表");
        }
        assumptions.add("Hive 主键元数据不可用时，业务键仅按命名规则推断并需人工确认");
        return new SourceSnapshot(tables, assumptions);
    }

    private StoredDatasource datasource(long id) {
        return jdbc.query("SELECT id,db_type,jdbc_url,username,password_secret,enabled,last_test_status "
                + "FROM datasource_config WHERE id=?", result -> {
                    if (!result.next()) {
                        throw ApiException.notFound("来源数据源不存在: " + id);
                    }
                    return new StoredDatasource(result.getLong("id"), result.getString("db_type"),
                            result.getString("jdbc_url"), result.getString("username"),
                            result.getString("password_secret"), result.getBoolean("enabled"),
                            result.getString("last_test_status"));
                }, id);
    }

    private String decrypt(String value) {
        return value == null || value.isBlank() ? "" : cipher.decrypt(value);
    }

    static String canonicalType(String input, int size, int decimalDigits) {
        if (input == null) {
            return "STRING";
        }
        String type = input.trim().toUpperCase(Locale.ROOT).replaceAll("\\s*\\(.*\\)", "");
        return switch (type) {
            case "CHAR", "CHARACTER" -> "CHAR(" + boundedSize(size, 1) + ")";
            case "VARCHAR", "CHARACTER VARYING", "VARCHAR2" -> "VARCHAR(" + boundedSize(size, 1000) + ")";
            case "DECIMAL", "NUMERIC", "NUMBER" -> {
                int precision = size > 0 ? Math.min(size, 1000) : 38;
                yield "DECIMAL(" + precision + "," + Math.min(precision, Math.max(0, decimalDigits)) + ")";
            }
            case "INT", "INTEGER", "INT4" -> "INT";
            case "BIGINT", "INT8" -> "BIGINT";
            case "SMALLINT", "INT2" -> "SMALLINT";
            case "TINYINT" -> "TINYINT";
            case "FLOAT" -> "FLOAT";
            case "DOUBLE", "DOUBLE PRECISION", "FLOAT8" -> "DOUBLE";
            case "REAL", "FLOAT4" -> "REAL";
            case "BOOLEAN", "BOOL" -> "BOOLEAN";
            case "DATE" -> "DATE";
            case "TIMESTAMP", "DATETIME", "TIMESTAMP WITH TIME ZONE", "TIMESTAMPTZ" -> "TIMESTAMP";
            case "TIME" -> "TIME";
            case "BINARY", "VARBINARY", "BYTEA" -> "BINARY";
            case "STRING", "TEXT", "CLOB", "JSON", "JSONB", "UUID" -> type.equals("STRING") ? "STRING" : "TEXT";
            default -> "STRING";
        };
    }

    private static int boundedSize(int size, int fallback) {
        return size > 0 && size <= 65535 ? size : fallback;
    }

    private static boolean systemSchema(String schema) {
        if (schema == null) {
            return false;
        }
        String value = schema.toUpperCase(Locale.ROOT);
        return value.equals("INFORMATION_SCHEMA") || value.equals("SYS") || value.equals("SYSTEM")
                || value.equals("PG_CATALOG") || value.equals("PG_TOAST");
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static void validateJdbcUrl(StoredDatasource datasource) {
        String prefix = "H2".equals(datasource.dbType()) ? "jdbc:h2:" : "jdbc:postgresql:";
        String url = datasource.jdbcUrl();
        if (!url.startsWith(prefix) || url.matches("(?i).*(?:password|pwd)=.*")
                || url.matches("(?i).*(?:\\bINIT\\s*=|RUNSCRIPT|CREATE\\s+ALIAS|allowMultiQueries\\s*=\\s*true).*")) {
            throw ApiException.badRequest("JDBC URL 与来源类型不匹配，或包含密码、初始化脚本及多语句等危险参数");
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n\\t]", " ").substring(0,
                Math.min(200, value.length()));
    }

    private static String safeMessage(Exception exception, String password) {
        String message = exception.getMessage() == null ? "连接或元数据读取失败" : exception.getMessage();
        if (password != null && !password.isBlank()) {
            message = message.replace(password, "******");
        }
        message = message.replaceAll("(?i)(password|pwd)=([^;\\s]+)", "$1=******");
        return message.substring(0, Math.min(400, message.length()));
    }

    private record StoredDatasource(long id, String dbType, String jdbcUrl, String username, String passwordSecret,
            boolean enabled, String lastTestStatus) {
    }
}
