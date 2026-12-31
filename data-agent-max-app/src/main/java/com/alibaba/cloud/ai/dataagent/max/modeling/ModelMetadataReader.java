/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

/** Actual source metadata boundary; tests can supply snapshots without simulating connector success. */
public interface ModelMetadataReader {

    SourceSnapshot read(ModelProject project);

    record SourceSnapshot(List<SourceTable> tables, List<String> assumptions) {
        public SourceSnapshot {
            tables = List.copyOf(tables);
            assumptions = List.copyOf(assumptions);
        }
    }

    record SourceTable(String schema, String name, List<SourceColumn> columns) {
        public SourceTable {
            columns = List.copyOf(columns);
        }
    }

    record SourceColumn(String name, String type, boolean nullable, boolean primaryKey) {
    }
}
