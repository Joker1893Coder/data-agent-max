/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HiveMetadataReaderTest {

    @Test
    @SuppressWarnings("unchecked")
    void readsTablesColumnsPartitionsAndStorageDetails() throws Exception {
        HiveJdbcClient client = mock(HiveJdbcClient.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        Statement statement = mock(Statement.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(connection.createStatement()).thenReturn(statement);
        ResultSet schemas = rows(List.of(Map.of("TABLE_SCHEM", "demo_db")));
        ResultSet tables = rows(List.of(Map.of(
                "TABLE_SCHEM", "demo_db", "TABLE_NAME", "fact_table", "TABLE_TYPE", "MANAGED_TABLE",
                "REMARKS", "fact remarks")));
        ResultSet columns = rows(List.of(
                Map.of("COLUMN_NAME", "id", "TYPE_NAME", "BIGINT", "NULLABLE", DatabaseMetaData.columnNoNulls,
                        "REMARKS", "identifier", "ORDINAL_POSITION", 1),
                Map.of("COLUMN_NAME", "dt", "TYPE_NAME", "STRING", "NULLABLE", DatabaseMetaData.columnNullable,
                        "REMARKS", "daily partition", "ORDINAL_POSITION", 2)));
        when(metadata.getSchemas()).thenReturn(schemas);
        when(metadata.getTables("demo_db", null, "%", null)).thenReturn(tables);
        when(metadata.getColumns("demo_db", null, "fact_table", "%")).thenReturn(columns);
        ResultSet describe = rows(List.of(
                Map.of("$1", "# Partition Information", "$2", ""),
                Map.of("$1", "# col_name", "$2", "data_type"),
                Map.of("$1", "dt", "$2", "string"),
                Map.of("$1", "# Detailed Table Information", "$2", ""),
                Map.of("$1", "Owner:", "$2", "hive_owner"),
                Map.of("$1", "Location:", "$2", "hdfs://nameservice/warehouse/fact_table"),
                Map.of("$1", "InputFormat:", "$2", "org.apache.hadoop.mapred.TextInputFormat"),
                Map.of("$1", "OutputFormat:", "$2", "org.apache.hadoop.hive.ql.io.HiveIgnoreKeyTextOutputFormat"),
                Map.of("$1", "Serde Library:", "$2", "org.apache.hadoop.hive.serde2.lazy.LazySimpleSerDe"),
                Map.of("$1", "numRows:", "$2", "12345"),
                Map.of("$1", "totalSize:", "$2", "67890")));
        when(statement.executeQuery("DESCRIBE FORMATTED `demo_db`.`fact_table`")).thenReturn(describe);
        when(client.withConnection(any(), any())).thenAnswer(invocation -> {
            HiveJdbcClient.ConnectionWork<HiveMetadata.Snapshot> work = invocation.getArgument(1);
            return work.run(connection);
        });

        HiveMetadata.Snapshot snapshot = new HiveMetadataReader(client, 6)
                .read(new HiveConnectionDetails(1, "jdbc:hive2://cdh6.internal:10000/demo_db", "hive", "secret", false));

        assertThat(snapshot.tables()).hasSize(1);
        HiveMetadata.Table table = snapshot.tables().get(0);
        assertThat(table.partitionColumns()).containsExactly("dt");
        assertThat(table.columns()).extracting(HiveMetadata.Column::partition).containsExactly(false, true);
        assertThat(table.owner()).isEqualTo("hive_owner");
        assertThat(table.rowCount()).isEqualTo(12345);
        assertThat(table.sizeBytes()).isEqualTo(67890);
        assertThat(table.inputFormat()).contains("TextInputFormat");
        assertThat(snapshot.warnings()).isEmpty();
        verify(statement).setQueryTimeout(6);
        verify(statement).setMaxRows(1000);
    }

    private static ResultSet rows(List<Map<String, Object>> rows) throws Exception {
        ResultSet result = mock(ResultSet.class);
        AtomicInteger cursor = new AtomicInteger(-1);
        when(result.next()).thenAnswer(invocation -> cursor.incrementAndGet() < rows.size());
        when(result.getString(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(cursor.get()).get(invocation.getArgument(0, String.class));
            return value == null ? null : value.toString();
        });
        when(result.getString(anyInt())).thenAnswer(invocation -> {
            Object value = rows.get(cursor.get()).get("$" + invocation.getArgument(0, Integer.class));
            return value == null ? null : value.toString();
        });
        when(result.getInt(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(cursor.get()).get(invocation.getArgument(0, String.class));
            return value instanceof Number number ? number.intValue() : 0;
        });
        return result;
    }
}
