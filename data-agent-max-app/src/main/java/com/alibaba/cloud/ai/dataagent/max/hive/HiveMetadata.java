/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.util.List;

/** Immutable metadata snapshot transferred from the remote reader to the local transaction. */
public final class HiveMetadata {

    private HiveMetadata() {
    }

    public record Column(String name, String type, boolean nullable, String comment, int ordinal,
            boolean partition) {
    }

    public record Table(String databaseName, String tableName, String tableType, String remarks, String owner,
            String location, String inputFormat, String outputFormat, String serdeLib,
            List<String> partitionColumns, List<Column> columns, Long rowCount, Long sizeBytes) {
    }

    public record Snapshot(List<Table> tables, List<String> warnings) {
        public long databases() {
            return tables.stream().map(Table::databaseName).distinct().count();
        }

        public long columns() {
            return tables.stream().mapToLong(table -> table.columns().size()).sum();
        }
    }
}
