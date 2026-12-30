/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.alibaba.cloud.ai.dataagent.max.ai.ModelChatService;
import com.alibaba.cloud.ai.dataagent.max.ai.ModelClientException;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.HiveDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

@ActiveProfiles("test")
@SpringBootTest(properties = { "max.data.seed-orders=0",
        "spring.datasource.url=jdbc:h2:mem:hive-service-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
class HiveServiceIntegrationTest {

    @Autowired
    private HiveService hive;

    @Autowired
    private HiveDemoSeedService demoSeed;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private HiveMetadataReader metadataReader;

    @MockitoBean
    private ModelChatService modelChat;

    @Test
    void demoIsExplicitIdempotentAndNeverTreatedAsLiveCdh() {
        HiveService.HiveDatasourceView datasource = hive.listDatasources().stream()
                .filter(HiveService.HiveDatasourceView::demo).findFirst().orElseThrow();
        assertThat(datasource.jdbcUrl()).isEqualTo(HiveDemoSeedService.DEMO_URL);
        assertThat(datasource.lastTestMessage()).contains("未验证任何真实 CDH");
        assertThat(hive.listTables(datasource.id(), null, null)).hasSize(36)
                .allSatisfy(table -> assertThat(table.demo()).isTrue());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hive_lineage_edge WHERE datasource_id=?", Long.class,
                datasource.id())).isEqualTo(76);

        long tableId = hive.listTables(datasource.id(), "ods", "orders").get(0).id();
        hive.updateDescription(tableId, "人工维护的订单事实表描述");
        demoSeed.run(new DefaultApplicationArguments());

        assertThat(hive.listTables(datasource.id(), null, null)).hasSize(36);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hive_lineage_edge WHERE datasource_id=?", Long.class,
                datasource.id())).isEqualTo(76);
        assertThat(hive.table(tableId).description()).isEqualTo("人工维护的订单事实表描述");
        HiveService.HiveConnectionTestView test = hive.testConnection(datasource.id());
        assertThat(test.success()).isFalse();
        assertThat(test.demo()).isTrue();
        assertThat(test.message()).contains("未发起网络请求", "未连接或验证真实 CDH");
        assertThatThrownBy(() -> hive.sync(datasource.id())).isInstanceOf(ApiException.class)
                .hasMessageContaining("不能执行 JDBC 同步");
    }

    @Test
    void tableFiltersDescriptionAndDeterministicAiFallbackWork() {
        long datasourceId = demoDatasourceId();
        assertThat(hive.listTables(datasourceId, null, "%")).isEmpty();
        HiveService.HiveTableView table = hive.listTables(datasourceId, "dwd", "order_detail").get(0);
        when(modelChat.chat(anyString(), anyString(), nullable(Long.class)))
                .thenThrow(new ModelClientException("test model unavailable"));

        HiveService.HiveTableInterpretation result = hive.interpret(table.id(), null);

        assertThat(result.source()).isEqualTo("LOCAL_FALLBACK");
        assertThat(result.model()).isEqualTo("deterministic-hive-metadata-v1");
        assertThat(result.summary()).contains("DEMO", "确定性本地回退");
        assertThat(result.partitions()).containsExactly("dt");
        assertThat(result.keys()).isNotEmpty();
        assertThat(result.qualitySuggestions()).isNotEmpty();
        assertThat(result.usageScenarios()).isNotEmpty();
    }

    @Test
    void nonBlankAiTextIsReturnedAndLabelled() {
        long tableId = hive.listTables(demoDatasourceId(), "dws", "sales_daily").get(0).id();
        when(modelChat.chat(anyString(), anyString(), nullable(Long.class))).thenReturn("  来自模型的表用途摘要  ");

        HiveService.HiveTableInterpretation result = hive.interpret(tableId, null);

        assertThat(result.summary()).isEqualTo("来自模型的表用途摘要");
        assertThat(result.source()).isEqualTo("AI");
        assertThat(result.qualitySuggestions()).isNotEmpty();
    }

    @Test
    void syncIsTransactionalIdempotentAndPreservesHumanDescription() {
        String url = "jdbc:hive2://cdh6-test.internal:10000/default";
        jdbc.update("INSERT INTO datasource_config(name,db_type,jdbc_url,username,enabled) "
                + "VALUES('Hive integration fake','HIVE',?,'hive',TRUE)", url);
        long datasourceId = jdbc.queryForObject("SELECT id FROM datasource_config WHERE jdbc_url=?", Long.class, url);
        HiveMetadata.Table first = metadata("demo_db", "fact_orders", 1);
        HiveMetadata.Table second = metadata("demo_db", "dim_customer", 2);
        when(metadataReader.read(any())).thenReturn(new HiveMetadata.Snapshot(List.of(first, second), List.of()));

        HiveService.HiveSyncResult initial = hive.sync(datasourceId);
        assertThat(initial.tables()).isEqualTo(2);
        assertThat(initial.columns()).isEqualTo(4);
        Map<String, Long> ids = hive.listTables(datasourceId, null, null).stream()
                .collect(Collectors.toMap(HiveService.HiveTableView::tableName, HiveService.HiveTableView::id));
        hive.updateDescription(ids.get("fact_orders"), "HUMAN OWNED");
        hive.sync(datasourceId);

        assertThat(hive.listTables(datasourceId, null, null)).hasSize(2);
        assertThat(hive.table(ids.get("fact_orders")).description()).isEqualTo("HUMAN OWNED");
        assertThat(hive.listTables(datasourceId, null, null).stream()
                .collect(Collectors.toMap(HiveService.HiveTableView::tableName, HiveService.HiveTableView::id)))
                .isEqualTo(ids);

        when(metadataReader.read(any())).thenReturn(new HiveMetadata.Snapshot(List.of(second), List.of("test warning")));
        hive.sync(datasourceId);
        assertThat(hive.listTables(datasourceId, null, null)).extracting(HiveService.HiveTableView::tableName)
                .containsExactly("dim_customer");

        when(metadataReader.read(any())).thenThrow(new HiveJdbcClient.HiveJdbcException("sanitized read failure", null));
        assertThatThrownBy(() -> hive.sync(datasourceId)).isInstanceOf(ApiException.class)
                .hasMessageContaining("sanitized read failure");
        assertThat(hive.listTables(datasourceId, null, null)).hasSize(1);
    }

    @Test
    void tablePagesAreExactFilteredAndLegacyCompatible() {
        long datasourceId = demoDatasourceId();
        PageResponse<HiveService.HiveTableView> second = hive.listTables(datasourceId, null, null,
                PageRequest.of(2, 10));
        assertThat(second.total()).isEqualTo(36);
        assertThat(second.totalPages()).isEqualTo(4);
        assertThat(second.items()).hasSize(10);
        assertThat(hive.listTables(datasourceId, null, null, PageRequest.of(4, 10)).items()).hasSize(6);

        PageResponse<HiveService.HiveTableView> beyond = hive.listTables(datasourceId, null, null,
                PageRequest.of(99, 10));
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(36);

        List<HiveService.HiveTableView> legacyFiltered = hive.listTables(datasourceId, "dwd", "order_detail");
        PageResponse<HiveService.HiveTableView> filtered = hive.listTables(datasourceId, "dwd", "order_detail",
                PageRequest.of(1, 1));
        assertThat(filtered.total()).isEqualTo(legacyFiltered.size());
        assertThat(filtered.items()).hasSize(1);
        assertThat(filtered.items().get(0).tableName()).contains("order_detail");
        assertThat(hive.listTables(datasourceId, null, null)).hasSize(36);
    }

    private long demoDatasourceId() {
        return jdbc.queryForObject("SELECT id FROM datasource_config WHERE jdbc_url=?", Long.class,
                HiveDemoSeedService.DEMO_URL);
    }

    private HiveMetadata.Table metadata(String database, String table, int ordinal) {
        List<HiveMetadata.Column> columns = List.of(
                new HiveMetadata.Column("id", "BIGINT", false, "identifier", 1, false),
                new HiveMetadata.Column("dt", "STRING", false, "partition", 2, true));
        return new HiveMetadata.Table(database, table, "MANAGED_TABLE", "remote remarks " + ordinal, "owner",
                "hdfs://nameservice/" + table, "input", "output", "serde", List.of("dt"), columns, 100L, 1000L);
    }
}
