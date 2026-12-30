/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.bootstrap.HiveDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
@SpringBootTest(properties = { "max.data.seed-orders=0",
        "spring.datasource.url=jdbc:h2:mem:hive-lineage-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
class HiveLineageServiceIntegrationTest {

    @Autowired
    private HiveLineageService lineage;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void createReadUpdateDeleteAndDuplicateValidationWork() {
        long datasourceId = demoDatasourceId();
        HiveLineageService.LineageCommand command = new HiveLineageService.LineageCommand(datasourceId, "ods",
                "employees", "ads", "inventory_alert", "manual_etl", "SELECT 1 -- DEMO TEST", 92.5);
        HiveLineageService.LineageEdgeView created = lineage.create(command);
        assertThat(created.id()).isPositive();
        assertThat(created.transformType()).isEqualTo("MANUAL_ETL");
        assertThat(created.source()).isEqualTo(datasourceId + ":ods.employees");
        assertThat(lineage.edge(created.id()).confidence().doubleValue()).isEqualTo(92.5);

        HiveLineageService.LineageEdgeView updated = lineage.update(created.id(),
                new HiveLineageService.LineageCommand(datasourceId, "ods", "employees", "ads", "inventory_alert",
                        "manual_etl", "SELECT 2 -- DEMO TEST", 95.0));
        assertThat(updated.transformSql()).contains("SELECT 2");
        assertThat(updated.confidence().doubleValue()).isEqualTo(95);
        assertThatThrownBy(() -> lineage.create(command)).isInstanceOf(ApiException.class)
                .hasMessageContaining("已存在");

        HiveLineageService.LineageGraph graph = lineage.graph(datasourceId, "ods.employees");
        assertThat(graph.edges()).anyMatch(edge -> edge.id() == created.id());
        lineage.delete(created.id());
        assertThatThrownBy(() -> lineage.edge(created.id())).isInstanceOf(ApiException.class);
    }

    @Test
    void selfEdgesAndBackEdgesCreatingCyclesAreRejected() {
        long datasourceId = demoDatasourceId();
        assertThatThrownBy(() -> lineage.create(new HiveLineageService.LineageCommand(datasourceId, "ods", "orders",
                "ods", "orders", "SELF", null, 100.0))).isInstanceOf(ApiException.class)
                .hasMessageContaining("有向环");
        assertThatThrownBy(() -> lineage.create(new HiveLineageService.LineageCommand(datasourceId, "ads",
                "executive_sales", "ods", "orders", "BACK_EDGE", null, 100.0))).isInstanceOf(ApiException.class)
                .hasMessageContaining("有向环");
        assertThatThrownBy(() -> lineage.create(new HiveLineageService.LineageCommand(datasourceId, "ods",
                "orders`;DROP", "ads", "inventory_alert", "BAD", null, 100.0))).isInstanceOf(ApiException.class);
    }

    @Test
    void impactReturnsBoundedDeterministicPathsInBothDirections() {
        long datasourceId = demoDatasourceId();
        HiveLineageService.LineageImpact downstream = lineage.impact(datasourceId, "ods", "orders",
                HiveLineageService.LineageDirection.DOWNSTREAM);
        assertThat(downstream.root()).isEqualTo(datasourceId + ":ods.orders");
        assertThat(downstream.nodes().size()).isBetween(2, 200);
        assertThat(downstream.paths().size()).isBetween(Integer.valueOf(1), Integer.valueOf(100));
        assertThat(downstream.maxDepth()).isEqualTo(12);
        assertThat(downstream.paths()).allSatisfy(path -> assertThat(path.get(0)).isEqualTo(downstream.root()));
        assertThat(downstream.nodes()).extracting(HiveLineageService.AssetNode::key).doesNotHaveDuplicates();
        assertThat(downstream.nodes()).extracting(HiveLineageService.AssetNode::key)
                .contains(datasourceId + ":dwd.order_detail");

        HiveLineageService.LineageImpact upstream = lineage.impact(datasourceId, "ads", "executive_sales",
                HiveLineageService.LineageDirection.UPSTREAM);
        assertThat(upstream.nodes().size()).isBetween(2, 200);
        assertThat(upstream.nodes()).extracting(HiveLineageService.AssetNode::key)
                .contains(datasourceId + ":dws.sales_daily");
        assertThat(upstream.paths()).allSatisfy(path -> assertThat(path.get(0)).isEqualTo(upstream.root()));
    }

    @Test
    void impactTerminatesEvenIfLegacyStorageAlreadyContainsACycle() {
        long datasourceId = demoDatasourceId();
        jdbc.update("INSERT INTO hive_lineage_edge(datasource_id,source_database,source_table,target_database,"
                + "target_table,transform_type,confidence) VALUES(?,'ads','executive_sales','ods','orders',"
                + "'LEGACY_TEST_CYCLE',100)", datasourceId);
        try {
            HiveLineageService.LineageImpact impact = lineage.impact(datasourceId, "ods", "orders",
                    HiveLineageService.LineageDirection.DOWNSTREAM);
            assertThat(impact.nodes().size()).isLessThanOrEqualTo(200);
            assertThat(impact.paths().size()).isLessThanOrEqualTo(100);
            assertThat(impact.nodes()).extracting(HiveLineageService.AssetNode::key).doesNotHaveDuplicates();
        }
        finally {
            jdbc.update("DELETE FROM hive_lineage_edge WHERE datasource_id=? AND transform_type='LEGACY_TEST_CYCLE'",
                    datasourceId);
        }
    }

    private long demoDatasourceId() {
        return jdbc.queryForObject("SELECT id FROM datasource_config WHERE jdbc_url=?", Long.class,
                HiveDemoSeedService.DEMO_URL);
    }
}
