/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads HiveServer2 metadata only; no user SQL is accepted by this class. */
@Component
public class HiveMetadataReader {

    private static final int MAX_DATABASES = 100;

    private static final int MAX_TABLES = 2000;

    private static final int MAX_COLUMNS = 500;

    private final HiveJdbcClient client;

    private final int queryTimeoutSeconds;

    public HiveMetadataReader(HiveJdbcClient client,
            @Value("${max.hive.metadata-query-timeout-seconds:6}") int queryTimeoutSeconds) {
        this.client = client;
        this.queryTimeoutSeconds = Math.max(1, Math.min(queryTimeoutSeconds, 30));
    }

    public HiveMetadata.Snapshot read(HiveConnectionDetails details) {
        if (details.demo()) {
            throw new IllegalArgumentException("DEMO 数据源不能执行真实 JDBC 元数据同步");
        }
        try {
            return client.withConnection(details, this::readSnapshot);
        }
        catch (HiveJdbcClient.HiveJdbcException exception) {
            throw new HiveJdbcClient.HiveJdbcException(
                    HiveJdbcClient.safeMessage(exception, details.password()), exception.getCause());
        }
    }

    private HiveMetadata.Snapshot readSnapshot(Connection connection) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        List<String> databases = databases(metadata);
        List<HiveMetadata.Table> tables = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (String database : databases) {
            try (ResultSet result = metadata.getTables(database, null, "%", null)) {
                while (result.next()) {
                    if (tables.size() >= MAX_TABLES) {
                        throw new IllegalArgumentException("Hive 元数据表数量超过 " + MAX_TABLES + " 上限");
                    }
                    String tableDatabase = result.getString("TABLE_SCHEM");
                    if (tableDatabase == null || tableDatabase.isBlank()) {
                        tableDatabase = database;
                    }
                    String checkedDatabase = HiveJdbcUrlValidator.identifier(tableDatabase, "数据库", 160);
                    String table = HiveJdbcUrlValidator.identifier(result.getString("TABLE_NAME"), "表", 200);
                    List<HiveMetadata.Column> columns = columns(metadata, checkedDatabase, table);
                    DescribeDetails describe = describe(connection, checkedDatabase, table, warnings);
                    Set<String> partitionNames = describe.partitions();
                    List<HiveMetadata.Column> checkedColumns = columns.stream()
                            .map(column -> new HiveMetadata.Column(column.name(), column.type(), column.nullable(),
                                    column.comment(), column.ordinal(), partitionNames.contains(column.name())))
                            .toList();
                    tables.add(new HiveMetadata.Table(checkedDatabase, table, result.getString("TABLE_TYPE"),
                            bounded(result.getString("REMARKS"), 4000), bounded(describe.owner(), 120),
                            bounded(describe.location(), 1000), bounded(describe.inputFormat(), 500),
                            bounded(describe.outputFormat(), 500), bounded(describe.serdeLib(), 500),
                            List.copyOf(partitionNames), checkedColumns, describe.rowCount(), describe.sizeBytes()));
                }
            }
        }
        return new HiveMetadata.Snapshot(List.copyOf(tables), List.copyOf(warnings));
    }

    private List<String> databases(DatabaseMetaData metadata) throws SQLException {
        Set<String> databases = new LinkedHashSet<>();
        try (ResultSet result = metadata.getSchemas()) {
            while (result.next()) {
                if (databases.size() >= MAX_DATABASES) {
                    throw new IllegalArgumentException("Hive 数据库数量超过 " + MAX_DATABASES + " 上限");
                }
                databases.add(HiveJdbcUrlValidator.identifier(result.getString("TABLE_SCHEM"), "数据库", 160));
            }
        }
        return List.copyOf(databases);
    }

    private List<HiveMetadata.Column> columns(DatabaseMetaData metadata, String database, String table)
            throws SQLException {
        List<HiveMetadata.Column> columns = new ArrayList<>();
        try (ResultSet result = metadata.getColumns(database, null, table, "%")) {
            while (result.next()) {
                if (columns.size() >= MAX_COLUMNS) {
                    throw new IllegalArgumentException("Hive 表 " + database + "." + table + " 的列数超过上限");
                }
                String name = HiveJdbcUrlValidator.identifier(result.getString("COLUMN_NAME"), "列", 200);
                int nullable = result.getInt("NULLABLE");
                columns.add(new HiveMetadata.Column(name, bounded(result.getString("TYPE_NAME"), 200),
                        nullable != DatabaseMetaData.columnNoNulls, bounded(result.getString("REMARKS"), 1000),
                        result.getInt("ORDINAL_POSITION"), false));
            }
        }
        return List.copyOf(columns);
    }

    /** DESCRIBE FORMATTED is generated solely from already whitelisted identifiers. */
    private DescribeDetails describe(Connection connection, String database, String table, List<String> warnings) {
        String sql = "DESCRIBE FORMATTED `" + database + "`.`" + table + "`";
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds);
            statement.setMaxRows(1000);
            try (ResultSet result = statement.executeQuery(sql)) {
                return parseDescribe(result);
            }
        }
        catch (SQLException exception) {
            warnings.add(database + "." + table + "：分区或存储详情不可用（已保留 DatabaseMetaData 表列信息）");
            return DescribeDetails.empty();
        }
    }

    private DescribeDetails parseDescribe(ResultSet result) throws SQLException {
        Set<String> partitions = new LinkedHashSet<>();
        boolean partitionSection = false;
        String owner = null;
        String location = null;
        String inputFormat = null;
        String outputFormat = null;
        String serde = null;
        Long rowCount = null;
        Long sizeBytes = null;
        while (result.next()) {
            String first = clean(result.getString(1));
            String second = clean(result.getString(2));
            String lower = first.toLowerCase(Locale.ROOT);
            if (lower.startsWith("# partition information")) {
                partitionSection = true;
                continue;
            }
            if (partitionSection) {
                if (first.startsWith("#")) {
                    if (!lower.startsWith("# col_name")) {
                        partitionSection = false;
                    }
                    continue;
                }
                if (!first.isEmpty()) {
                    partitions.add(HiveJdbcUrlValidator.identifier(first, "分区列", 200));
                }
                continue;
            }
            String value = second == null ? "" : second;
            if (lower.startsWith("owner:")) {
                owner = value;
            }
            else if (lower.startsWith("location:")) {
                location = value;
            }
            else if (lower.startsWith("inputformat:")) {
                inputFormat = value;
            }
            else if (lower.startsWith("outputformat:")) {
                outputFormat = value;
            }
            else if (lower.startsWith("serde library:")) {
                serde = value;
            }
            else if (lower.startsWith("numrows:")) {
                rowCount = nonNegativeLong(value);
            }
            else if (lower.startsWith("totalsize:")) {
                sizeBytes = nonNegativeLong(value);
            }
        }
        return new DescribeDetails(partitions, owner, location, inputFormat, outputFormat, serde, rowCount, sizeBytes);
    }

    private static Long nonNegativeLong(String value) {
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed >= 0 ? parsed : null;
        }
        catch (RuntimeException exception) {
            return null;
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String bounded(String value, int maximum) {
        if (value == null) {
            return null;
        }
        return value.substring(0, Math.min(maximum, value.length()));
    }

    private record DescribeDetails(Set<String> partitions, String owner, String location, String inputFormat,
            String outputFormat, String serdeLib, Long rowCount, Long sizeBytes) {
        static DescribeDetails empty() {
            return new DescribeDetails(new LinkedHashSet<>(), null, null, null, null, null, null, null);
        }
    }
}
