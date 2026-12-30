/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.hive.HiveMetadata;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Explicitly local/manual V3 column examples. No Hive Hook or live lineage capture is implied. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class ColumnGovernanceDemoSeedService implements ApplicationRunner {

    private static final int POLICY_COUNT = 50;

    private static final int EDGE_COUNT = 30;

    private static final String[] SENSITIVITIES = { "PUBLIC", "INTERNAL", "SENSITIVE", "RESTRICTED" };

    private static final String[] REVIEW_STATUSES = { "DRAFT", "IN_REVIEW", "APPROVED", "REJECTED" };

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final boolean enabled;

    public ColumnGovernanceDemoSeedService(JdbcTemplate jdbc, ObjectMapper objectMapper,
            @Value("${max.hive.demo-seed-enabled:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public synchronized void run(ApplicationArguments arguments) {
        if (!enabled) {
            return;
        }
        Long datasourceId = jdbc.query("SELECT id FROM datasource_config WHERE db_type='HIVE' AND jdbc_url=?",
                result -> result.next() ? result.getLong(1) : null, HiveDemoSeedService.DEMO_URL);
        if (datasourceId == null) {
            return;
        }
        List<DemoTable> tables = demoTables(datasourceId);
        Long adminId = jdbc.query("SELECT id FROM app_user WHERE username='admin'",
                result -> result.next() ? result.getLong(1) : null);
        seedPolicies(datasourceId, tables, adminId);
        seedEdges(datasourceId, tables, adminId);
    }

    private void seedPolicies(long datasourceId, List<DemoTable> tables, Long adminId) {
        int index = 0;
        for (DemoTable table : tables) {
            for (HiveMetadata.Column column : table.columns()) {
                if (index >= POLICY_COUNT) {
                    return;
                }
                String sensitivity = SENSITIVITIES[index % SENSITIVITIES.length];
                Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM hive_column_policy WHERE datasource_id=? "
                        + "AND database_name=? AND table_name=? AND column_name=?", Integer.class, datasourceId,
                        table.databaseName(), table.tableName(), column.name());
                if (count == null || count == 0) {
                    jdbc.update("INSERT INTO hive_column_policy(datasource_id,database_name,table_name,column_name,"
                            + "description,sensitivity,term_code,owner,review_status,quality_score,tags,updated_by) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", datasourceId, table.databaseName(), table.tableName(),
                            column.name(), "[DEMO] 人工维护的 " + column.name() + " 字段口径；不是自动扫描结论",
                            sensitivity, "term_" + String.format("%03d", index % 80 + 1), "demo-data-steward",
                            REVIEW_STATUSES[index % REVIEW_STATUSES.length], BigDecimal.valueOf(80 + index % 20),
                            "DEMO,MANUAL,COLUMN_GOVERNANCE", adminId);
                }
                index++;
            }
        }
        if (index != POLICY_COUNT) {
            throw new IllegalStateException("Hive Demo 至少需要 50 个可治理物理列");
        }
    }

    private void seedEdges(long datasourceId, List<DemoTable> tables, Long adminId) {
        for (DemoColumnEdge edge : demoEdges(tables)) {
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM hive_column_lineage WHERE datasource_id=? "
                    + "AND source_database=? AND source_table=? AND source_column=? AND target_database=? "
                    + "AND target_table=? AND target_column=? AND transform_type='DEMO_MANUAL'", Integer.class,
                    datasourceId, edge.sourceDatabase(), edge.sourceTable(), edge.sourceColumn(), edge.targetDatabase(),
                    edge.targetTable(), edge.targetColumn());
            if (count != null && count > 0) {
                continue;
            }
            String expression = "-- DEMO ONLY: manual column mapping; no automatic Hive Hook capture\n"
                    + edge.sourceColumn();
            jdbc.update("INSERT INTO hive_column_lineage(datasource_id,source_database,source_table,source_column,"
                    + "target_database,target_table,target_column,expression,transform_type,created_by) "
                    + "VALUES(?,?,?,?,?,?,?,?,'DEMO_MANUAL',?)", datasourceId, edge.sourceDatabase(), edge.sourceTable(),
                    edge.sourceColumn(), edge.targetDatabase(), edge.targetTable(), edge.targetColumn(), expression,
                    adminId);
        }
    }

    private List<DemoColumnEdge> demoEdges(List<DemoTable> tables) {
        List<DemoTable> ods = tables.stream().filter(table -> table.databaseName().equals("ods")).toList();
        List<DemoTable> dwd = tables.stream().filter(table -> table.databaseName().equals("dwd")).toList();
        List<DemoTable> dws = tables.stream().filter(table -> table.databaseName().equals("dws")).toList();
        if (ods.size() < 12 || dwd.size() < 10 || dws.size() < 6) {
            throw new IllegalStateException("Hive Demo 列血缘需要完整的 ODS、DWD、DWS 表演示元数据");
        }
        List<DemoColumnEdge> edges = new ArrayList<>(EDGE_COUNT);
        for (int index = 0; index < 12; index++) {
            edges.add(edge(ods.get(index), dwd.get(index % dwd.size()), "record_id"));
            edges.add(edge(ods.get(index), dwd.get((index + 3) % dwd.size()), "amount"));
        }
        for (int index = 0; index < 6; index++) {
            edges.add(edge(ods.get(index), dws.get(index), "event_time"));
        }
        if (edges.size() != EDGE_COUNT) {
            throw new IllegalStateException("Hive Demo 必须包含恰好 30 条手工列血缘边");
        }
        return List.copyOf(edges);
    }

    private DemoColumnEdge edge(DemoTable source, DemoTable target, String column) {
        if (!source.hasColumn(column) || !target.hasColumn(column)) {
            throw new IllegalStateException("Hive Demo 列血缘端点不是实际物理列: " + column);
        }
        return new DemoColumnEdge(source.databaseName(), source.tableName(), column, target.databaseName(),
                target.tableName(), column);
    }

    private List<DemoTable> demoTables(long datasourceId) {
        return jdbc.query("SELECT id,database_name,table_name,columns_json FROM hive_table_asset "
                + "WHERE datasource_id=? ORDER BY id", (result, rowNum) -> new DemoTable(result.getLong("id"),
                        result.getString("database_name"), result.getString("table_name"),
                        readColumns(result.getString("columns_json"))), datasourceId);
    }

    private List<HiveMetadata.Column> readColumns(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<HiveMetadata.Column>>() {
            });
        }
        catch (Exception exception) {
            throw new IllegalStateException("Hive Demo 表字段元数据无法解析", exception);
        }
    }

    private record DemoTable(long id, String databaseName, String tableName, List<HiveMetadata.Column> columns) {
        boolean hasColumn(String name) {
            return columns.stream().anyMatch(column -> column.name().equals(name));
        }
    }

    private record DemoColumnEdge(String sourceDatabase, String sourceTable, String sourceColumn,
            String targetDatabase, String targetTable, String targetColumn) {
    }
}
