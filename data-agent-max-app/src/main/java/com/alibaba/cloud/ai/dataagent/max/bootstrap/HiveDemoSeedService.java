/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.hive.HiveMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Local-only CDH-shaped demo metadata. It never opens a socket or represents a live cluster. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class HiveDemoSeedService implements ApplicationRunner {

    public static final String DEMO_URL = "jdbc:hive2://demo-cdh6.invalid:10000/default";

    private static final String[] ODS = { "orders", "order_items", "customers", "products", "campaigns", "stores",
            "inventory_snapshot", "payments", "refunds", "page_events", "suppliers", "employees" };

    private static final String[] DWD = { "order_detail", "customer_detail", "product_detail", "campaign_detail",
            "store_detail", "inventory_detail", "payment_detail", "refund_detail", "traffic_event_detail",
            "supplier_detail" };

    private static final String[] DWS = { "sales_daily", "customer_profile", "product_sales_daily", "campaign_daily",
            "store_sales_daily", "inventory_daily", "payment_daily", "traffic_daily" };

    private static final String[] ADS = { "executive_sales", "regional_performance", "channel_roi", "customer_retention",
            "product_ranking", "inventory_alert" };

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final boolean enabled;

    public HiveDemoSeedService(JdbcTemplate jdbc, ObjectMapper objectMapper,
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
        long datasourceId = demoDatasource();
        for (DemoTable table : demoTables()) {
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM hive_table_asset WHERE datasource_id=? "
                    + "AND database_name=? AND table_name=?", Integer.class, datasourceId, table.databaseName(),
                    table.tableName());
            if (count != null && count > 0) {
                continue; // Preserve human descriptions and any local governance edits on restart.
            }
            jdbc.update("INSERT INTO hive_table_asset(datasource_id,database_name,table_name,table_type,description,"
                    + "owner,location,input_format,output_format,serde_lib,partition_columns,columns_json,row_count,"
                    + "size_bytes,quality_score,tags,last_synced_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NULL)",
                    datasourceId, table.databaseName(), table.tableName(), table.tableType(), table.description(),
                    "demo-data-platform", "hdfs://demo-cdh6.invalid:8020/warehouse/" + table.databaseName() + ".db/"
                            + table.tableName() + "__DEMO_ONLY",
                    "org.apache.hadoop.mapred.TextInputFormat", "org.apache.hadoop.hive.ql.io.HiveIgnoreKeyTextOutputFormat",
                    "org.apache.hadoop.hive.serde2.lazy.LazySimpleSerDe", "dt", columnsJson(table),
                    table.rowCount(), table.rowCount() * 137, BigDecimal.valueOf(88 + table.index() % 10),
                    "DEMO,CDH6-shaped,STATIC_METADATA," + table.databaseName());
        }
        Long adminId = jdbc.query("SELECT id FROM app_user WHERE username='admin'",
                result -> result.next() ? result.getLong(1) : null);
        for (DemoEdge edge : demoEdges()) {
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM hive_lineage_edge WHERE datasource_id=? "
                    + "AND source_database=? AND source_table=? AND target_database=? AND target_table=? "
                    + "AND transform_type='DEMO_ETL'", Integer.class, datasourceId, edge.sourceDatabase(),
                    edge.sourceTable(), edge.targetDatabase(), edge.targetTable());
            if (count != null && count > 0) {
                continue;
            }
            String sql = "-- DEMO ONLY: manually seeded table-level lineage, not captured from a live CDH cluster\n"
                    + "INSERT OVERWRITE TABLE " + edge.targetDatabase() + "." + edge.targetTable()
                    + " PARTITION(dt='demo') SELECT * FROM " + edge.sourceDatabase() + "." + edge.sourceTable();
            jdbc.update("INSERT INTO hive_lineage_edge(datasource_id,source_database,source_table,target_database,"
                    + "target_table,transform_type,transform_sql,confidence,created_by) VALUES(?,?,?,?,?,'DEMO_ETL',?,?,?)",
                    datasourceId, edge.sourceDatabase(), edge.sourceTable(), edge.targetDatabase(), edge.targetTable(),
                    sql, BigDecimal.valueOf(80), adminId);
        }
    }

    private long demoDatasource() {
        List<Long> existing = jdbc.queryForList("SELECT id FROM datasource_config WHERE db_type='HIVE' AND jdbc_url=?",
                Long.class, DEMO_URL);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        long nextId = jdbc.queryForObject("SELECT COALESCE(MAX(id),0)+1 FROM datasource_config", Long.class);
        jdbc.update("INSERT INTO datasource_config(id,name,db_type,jdbc_url,username,password_secret,enabled,"
                + "last_test_status,last_test_message) VALUES(?,?,?,?,?,NULL,TRUE,'DEMO',?)", nextId,
                "[DEMO] CDH6 Hive 元数据（未连接真实集群）", "HIVE", DEMO_URL, "demo",
                "DEMO 静态本地元数据；.invalid 占位地址不可连接，未验证任何真实 CDH 环境");
        return nextId;
    }

    private List<DemoTable> demoTables() {
        List<DemoTable> tables = new ArrayList<>(36);
        addTables(tables, "ods", ODS);
        addTables(tables, "dwd", DWD);
        addTables(tables, "dws", DWS);
        addTables(tables, "ads", ADS);
        return List.copyOf(tables);
    }

    private void addTables(List<DemoTable> tables, String database, String[] names) {
        for (String name : names) {
            int index = tables.size();
            tables.add(new DemoTable(database, name, index, 100000L + index * 7919L));
        }
    }

    private List<DemoEdge> demoEdges() {
        List<DemoEdge> edges = new ArrayList<>(76);
        for (int index = 0; index < ODS.length; index++) {
            edges.add(new DemoEdge("ods", ODS[index], "dwd", DWD[index % DWD.length]));
            edges.add(new DemoEdge("ods", ODS[index], "dwd", DWD[(index + 3) % DWD.length]));
        }
        for (int index = 0; index < DWD.length; index++) {
            edges.add(new DemoEdge("dwd", DWD[index], "dws", DWS[index % DWS.length]));
            edges.add(new DemoEdge("dwd", DWD[index], "dws", DWS[(index + 1) % DWS.length]));
        }
        for (int index = 0; index < DWS.length; index++) {
            edges.add(new DemoEdge("dws", DWS[index], "ads", ADS[index % ADS.length]));
            edges.add(new DemoEdge("dws", DWS[index], "ads", ADS[(index + 1) % ADS.length]));
        }
        for (int index = 0; index < DWD.length; index++) {
            edges.add(new DemoEdge("dwd", DWD[index], "ads", ADS[index % ADS.length]));
        }
        for (int index = 0; index < 6; index++) {
            edges.add(new DemoEdge("ods", ODS[index], "dws", DWS[index]));
        }
        if (edges.size() != 76) {
            throw new IllegalStateException("Hive Demo lineage must contain exactly 76 edges");
        }
        return List.copyOf(edges);
    }

    private String columnsJson(DemoTable table) {
        String businessKey = businessKey(table.tableName());
        List<HiveMetadata.Column> columns = List.of(
                new HiveMetadata.Column("record_id", "BIGINT", false, "[DEMO] surrogate record identifier", 1, false),
                new HiveMetadata.Column(businessKey, "STRING", true, "[DEMO] business join key candidate", 2, false),
                new HiveMetadata.Column("amount", "DECIMAL(18,2)", true, "[DEMO] example measure", 3, false),
                new HiveMetadata.Column("event_time", "TIMESTAMP", true, "[DEMO] example event timestamp", 4, false),
                new HiveMetadata.Column("dt", "STRING", false, "[DEMO] daily partition, yyyy-MM-dd", 5, true));
        try {
            return objectMapper.writeValueAsString(columns);
        }
        catch (Exception exception) {
            throw new IllegalStateException("无法序列化 Hive Demo 字段", exception);
        }
    }

    private String businessKey(String table) {
        if (table.contains("order") || table.contains("sales")) {
            return "order_id";
        }
        if (table.contains("customer")) {
            return "customer_id";
        }
        if (table.contains("product") || table.contains("inventory")) {
            return "product_id";
        }
        if (table.contains("campaign") || table.contains("channel")) {
            return "campaign_id";
        }
        return "business_id";
    }

    private record DemoTable(String databaseName, String tableName, int index, long rowCount) {
        String tableType() {
            return databaseName.equals("ads") ? "VIEW" : "MANAGED_TABLE";
        }

        String description() {
            return "[DEMO] CDH6 形状的 " + databaseName + " 层表 " + tableName
                    + "；静态本地种子，不是从真实 CDH 集群同步，字段与行数仅用于界面和血缘演示。";
        }
    }

    private record DemoEdge(String sourceDatabase, String sourceTable, String targetDatabase, String targetTable) {
    }
}
