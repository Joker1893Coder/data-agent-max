/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.math.BigDecimal;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.bootstrap.ColumnGovernanceDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.HiveDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
@SpringBootTest(properties = { "max.data.seed-orders=0",
        "spring.datasource.url=jdbc:h2:mem:column-governance-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@Transactional
class ColumnGovernanceServiceIntegrationTest {

    @Autowired
    private ColumnGovernanceService governance;

    @Autowired
    private ColumnGovernanceDemoSeedService demoSeed;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void demoContainsFourSensitivityLevelsFiftyPoliciesAndThirtyIdempotentManualEdges() {
        long datasourceId = demoDatasourceId();
        assertThat(count("hive_column_policy", datasourceId)).isEqualTo(50);
        assertThat(count("hive_column_lineage", datasourceId)).isEqualTo(30);
        assertThat(jdbc.queryForList("SELECT DISTINCT sensitivity FROM hive_column_policy WHERE datasource_id=? "
                + "ORDER BY sensitivity", String.class, datasourceId))
                .containsExactly("INTERNAL", "PUBLIC", "RESTRICTED", "SENSITIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hive_column_policy WHERE datasource_id=? "
                + "AND (tags NOT LIKE '%DEMO%' OR tags NOT LIKE '%MANUAL%')", Long.class, datasourceId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hive_column_lineage WHERE datasource_id=? "
                + "AND expression NOT LIKE '%no automatic Hive Hook capture%'", Long.class, datasourceId)).isZero();
        List<Long> policyIds = jdbc.queryForList("SELECT id FROM hive_column_policy WHERE datasource_id=? ORDER BY id",
                Long.class, datasourceId);
        List<Long> edgeIds = jdbc.queryForList("SELECT id FROM hive_column_lineage WHERE datasource_id=? ORDER BY id",
                Long.class, datasourceId);
        long editedId = policyIds.get(0);
        jdbc.update("UPDATE hive_column_policy SET description='HUMAN OWNED DESCRIPTION' WHERE id=?", editedId);

        demoSeed.run(new DefaultApplicationArguments());
        demoSeed.run(new DefaultApplicationArguments());

        assertThat(count("hive_column_policy", datasourceId)).isEqualTo(50);
        assertThat(count("hive_column_lineage", datasourceId)).isEqualTo(30);
        assertThat(jdbc.queryForList("SELECT id FROM hive_column_policy WHERE datasource_id=? ORDER BY id", Long.class,
                datasourceId)).isEqualTo(policyIds);
        assertThat(jdbc.queryForList("SELECT id FROM hive_column_lineage WHERE datasource_id=? ORDER BY id", Long.class,
                datasourceId)).isEqualTo(edgeIds);
        assertThat(jdbc.queryForObject("SELECT description FROM hive_column_policy WHERE id=?", String.class, editedId))
                .isEqualTo("HUMAN OWNED DESCRIPTION");
    }

    @Test
    void physicalColumnsMergeWithPolicyAndRepeatedUpsertKeepsOneRow() {
        long datasourceId = demoDatasourceId();
        long tableId = tableId(datasourceId, "dws", "sales_daily");
        List<ColumnGovernanceService.ColumnView> before = governance.columns(tableId);
        assertThat(before).hasSize(5).allSatisfy(column -> {
            assertThat(column.columnName()).isNotBlank();
            assertThat(column.type()).isNotBlank();
            assertThat(column.hasPolicy()).isFalse();
            assertThat(column.sensitivity()).isEqualTo("INTERNAL");
            assertThat(column.reviewStatus()).isEqualTo("DRAFT");
        });
        ColumnGovernanceService.ColumnView physical = before.stream()
                .filter(column -> column.columnName().equals("record_id")).findFirst().orElseThrow();
        assertThat(physical.comment()).contains("DEMO");

        ColumnGovernanceService.ColumnPolicyCommand command = new ColumnGovernanceService.ColumnPolicyCommand(
                "订单记录标识（人工复核）", "sensitive", "term_001", "owner-a", "in_review",
                new BigDecimal("98.75"), "MANUAL,TEST");
        ColumnGovernanceService.ColumnView first = governance.upsertPolicy(tableId, "RECORD_ID", command);
        assertThat(first.columnName()).isEqualTo("record_id");
        assertThat(first.policyId()).isNotNull();
        assertThat(first.hasPolicy()).isTrue();
        assertThat(first.description()).isEqualTo("订单记录标识（人工复核）");
        assertThat(first.comment()).contains("DEMO");
        assertThat(first.type()).isEqualTo("BIGINT");
        assertThat(first.sensitivity()).isEqualTo("SENSITIVE");
        assertThat(first.reviewStatus()).isEqualTo("IN_REVIEW");
        assertThat(first.qualityScore()).isEqualByComparingTo("98.75");

        ColumnGovernanceService.ColumnView second = governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand("更新后的描述", "RESTRICTED", "term_002", "owner-b",
                        "APPROVED", new BigDecimal("100.00"), "MANUAL,UPDATED"));
        assertThat(second.policyId()).isEqualTo(first.policyId());
        assertThat(second.owner()).isEqualTo("owner-b");
        assertThat(second.qualityScore()).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hive_column_policy WHERE datasource_id=? "
                + "AND database_name='dws' AND table_name='sales_daily' AND column_name='record_id'", Long.class,
                datasourceId)).isEqualTo(1);
        assertThat(governance.columns(tableId)).hasSize(5);
    }

    @Test
    void policyRejectsInvalidFieldsSensitivityScoresAndUnknownPhysicalColumns() {
        long tableId = tableId(demoDatasourceId(), "ads", "executive_sales");
        ColumnGovernanceService.ColumnPolicyCommand valid = policyCommand();
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand(valid.description(), "TOP_SECRET", valid.termCode(),
                        valid.owner(), valid.reviewStatus(), valid.qualityScore(), valid.tags())))
                .isInstanceOf(ApiException.class).hasMessageContaining("sensitivity");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand(valid.description(), valid.sensitivity(), valid.termCode(),
                        valid.owner(), "UNKNOWN", valid.qualityScore(), valid.tags())))
                .isInstanceOf(ApiException.class).hasMessageContaining("reviewStatus");
        for (BigDecimal invalidScore : List.of(new BigDecimal("-0.01"), new BigDecimal("100.01"),
                new BigDecimal("1.234"))) {
            assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                    new ColumnGovernanceService.ColumnPolicyCommand(valid.description(), valid.sensitivity(),
                            valid.termCode(), valid.owner(), valid.reviewStatus(), invalidScore, valid.tags())))
                    .isInstanceOf(ApiException.class).hasMessageContaining("qualityScore");
        }
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand("x".repeat(2001), valid.sensitivity(), valid.termCode(),
                        valid.owner(), valid.reviewStatus(), valid.qualityScore(), valid.tags())))
                .isInstanceOf(ApiException.class).hasMessageContaining("description");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand(valid.description(), valid.sensitivity(),
                        "x".repeat(81), valid.owner(), valid.reviewStatus(), valid.qualityScore(), valid.tags())))
                .isInstanceOf(ApiException.class).hasMessageContaining("termCode");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand(valid.description(), valid.sensitivity(), valid.termCode(),
                        "x".repeat(121), valid.reviewStatus(), valid.qualityScore(), valid.tags())))
                .isInstanceOf(ApiException.class).hasMessageContaining("owner");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id",
                new ColumnGovernanceService.ColumnPolicyCommand(valid.description(), valid.sensitivity(), valid.termCode(),
                        valid.owner(), valid.reviewStatus(), valid.qualityScore(), "x".repeat(1001))))
                .isInstanceOf(ApiException.class).hasMessageContaining("tags");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "missing_column", valid))
                .isInstanceOf(ApiException.class).hasMessageContaining("物理 Hive 列不存在");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id;DROP", valid))
                .isInstanceOf(ApiException.class).hasMessageContaining("标识符");
        assertThatThrownBy(() -> governance.upsertPolicy(tableId, "record_id", null))
                .isInstanceOf(ApiException.class).hasMessageContaining("不能为空");
    }

    @Test
    void lineageCreateReadUpdateDeleteAndDuplicateValidationWork() {
        long datasourceId = demoDatasourceId();
        ColumnGovernanceService.ColumnLineageCommand command = new ColumnGovernanceService.ColumnLineageCommand(
                datasourceId, "ods", "customers", "RECORD_ID", "ads", "customer_retention", "record_id",
                "source.record_id -- MANUAL TEST", "manual_test");
        ColumnGovernanceService.ColumnLineageEdgeView created = governance.create(command);
        assertThat(created.id()).isPositive();
        assertThat(created.sourceColumn()).isEqualTo("record_id");
        assertThat(created.source()).isEqualTo(datasourceId + ":ods.customers.record_id");
        assertThat(created.target()).isEqualTo(datasourceId + ":ads.customer_retention.record_id");
        assertThat(created.transformType()).isEqualTo("MANUAL_TEST");
        assertThat(governance.edge(created.id()).expression()).contains("MANUAL TEST");
        assertThat(governance.graph(datasourceId, "ods.customers").edges()).anyMatch(edge -> edge.id() == created.id());

        ColumnGovernanceService.ColumnLineageCommand updatedCommand = new ColumnGovernanceService.ColumnLineageCommand(
                datasourceId, "ods", "customers", "record_id", "ads", "customer_retention", "record_id",
                "COALESCE(source.record_id, 'UNKNOWN')", "MANUAL_TEST");
        ColumnGovernanceService.ColumnLineageEdgeView updated = governance.update(created.id(), updatedCommand);
        assertThat(updated.expression()).contains("COALESCE");
        assertThatThrownBy(() -> governance.create(updatedCommand)).isInstanceOf(ApiException.class)
                .hasMessageContaining("已存在");
        assertThatThrownBy(() -> governance.create(new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "ods",
                "customers", "not_physical", "ads", "customer_retention", "record_id", null, "MANUAL_TEST")))
                .isInstanceOf(ApiException.class).hasMessageContaining("物理 Hive 列不存在");
        assertThatThrownBy(() -> governance.create(new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "ods",
                "missing_table", "record_id", "ads", "customer_retention", "record_id", null, "MANUAL_TEST")))
                .isInstanceOf(ApiException.class).hasMessageContaining("表资产");
        assertThatThrownBy(() -> governance.create(new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "ods",
                "customers", "record_id", "ads", "customer_retention", "record_id", "x".repeat(2001), "MANUAL_TEST")))
                .isInstanceOf(ApiException.class).hasMessageContaining("expression");
        assertThatThrownBy(() -> governance.create(new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "ods",
                "customers", "record_id", "ads", "customer_retention", "record_id", null, "BAD-TYPE")))
                .isInstanceOf(ApiException.class).hasMessageContaining("transformType");

        governance.delete(created.id());
        assertThatThrownBy(() -> governance.edge(created.id())).isInstanceOf(ApiException.class)
                .hasMessageContaining("不存在");
        assertThatThrownBy(() -> governance.delete(created.id())).isInstanceOf(ApiException.class);
    }

    @Test
    void selfMappingsAndMultiHopBackEdgesIncludingUpdatesAreRejected() {
        long datasourceId = demoDatasourceId();
        assertThatThrownBy(() -> governance.create(new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "ods",
                "orders", "RECORD_ID", "ods", "orders", "record_id", null, "SELF")))
                .isInstanceOf(ApiException.class).hasMessageContaining("有向环");

        ColumnGovernanceService.ColumnLineageEdgeView downstream = governance.create(
                new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "dwd", "order_detail", "record_id",
                        "ads", "executive_sales", "record_id", null, "MANUAL_CYCLE_TEST"));
        assertThatThrownBy(() -> governance.create(new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "ads",
                "executive_sales", "record_id", "ods", "orders", "record_id", null, "BACK_EDGE")))
                .isInstanceOf(ApiException.class).hasMessageContaining("有向环");
        assertThatThrownBy(() -> governance.update(downstream.id(),
                new ColumnGovernanceService.ColumnLineageCommand(datasourceId, "dwd", "order_detail", "record_id",
                        "dwd", "order_detail", "RECORD_ID", null, "MANUAL_CYCLE_TEST")))
                .isInstanceOf(ApiException.class).hasMessageContaining("更新会形成有向环");
    }

    @Test
    void impactAndGraphRetainColumnIdentityInBothDirections() {
        long datasourceId = demoDatasourceId();
        ColumnGovernanceService.ColumnLineageImpact downstream = governance.impact(datasourceId, "ods", "orders",
                "record_id", HiveLineageService.LineageDirection.DOWNSTREAM);
        assertThat(downstream.root()).isEqualTo(datasourceId + ":ods.orders.record_id");
        assertThat(downstream.nodes().size()).isBetween(2, 200);
        assertThat(downstream.paths()).isNotEmpty().allSatisfy(path -> assertThat(path.get(0))
                .isEqualTo(downstream.root()));
        assertThat(downstream.nodes()).extracting(ColumnGovernanceService.ColumnNode::key).doesNotHaveDuplicates();
        assertThat(downstream.nodes()).extracting(ColumnGovernanceService.ColumnNode::key)
                .contains(datasourceId + ":dwd.order_detail.record_id");
        assertThat(downstream.edges()).allSatisfy(edge -> {
            assertThat(edge.sourceColumn()).isNotBlank();
            assertThat(edge.targetColumn()).isNotBlank();
            assertThat(edge.source()).contains(".record_id");
        });

        ColumnGovernanceService.ColumnLineageImpact upstream = governance.impact(datasourceId, "dwd", "order_detail",
                "record_id", HiveLineageService.LineageDirection.UPSTREAM);
        assertThat(upstream.nodes()).extracting(ColumnGovernanceService.ColumnNode::key)
                .contains(datasourceId + ":ods.orders.record_id");
        assertThatThrownBy(() -> governance.impact(datasourceId, "dwd", "order_detail", "missing", null))
                .isInstanceOf(ApiException.class).hasMessageContaining("物理 Hive 列不存在");

        ColumnGovernanceService.ColumnLineageGraph graph = governance.graph(datasourceId, "dws.sales_daily");
        assertThat(graph.nodes()).extracting(ColumnGovernanceService.ColumnNode::columnName)
                .contains("record_id", "amount", "event_time", "dt");
        assertThat(graph.nodes()).allSatisfy(node -> assertThat(node.key()).endsWith("." + node.columnName()));
    }

    private ColumnGovernanceService.ColumnPolicyCommand policyCommand() {
        return new ColumnGovernanceService.ColumnPolicyCommand("description", "INTERNAL", "term_001", "owner",
                "DRAFT", new BigDecimal("90.00"), "TEST");
    }

    private long count(String table, long datasourceId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE datasource_id=?", Long.class,
                datasourceId);
    }

    private long tableId(long datasourceId, String database, String table) {
        return jdbc.queryForObject("SELECT id FROM hive_table_asset WHERE datasource_id=? AND database_name=? "
                + "AND table_name=?", Long.class, datasourceId, database, table);
    }

    private long demoDatasourceId() {
        return jdbc.queryForObject("SELECT id FROM datasource_config WHERE jdbc_url=?", Long.class,
                HiveDemoSeedService.DEMO_URL);
    }
}
