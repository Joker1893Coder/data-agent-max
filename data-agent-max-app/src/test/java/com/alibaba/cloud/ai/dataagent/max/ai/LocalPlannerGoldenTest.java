/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Golden semantic cases: every plan is executed and checked against known H2 results. */
class LocalPlannerGoldenTest {

    private static Connection connection;
    private final LocalPlanner planner = new LocalPlanner();
    private final SqlGuard guard = new SqlGuard();

    @BeforeAll
    static void createFixture() throws Exception {
        connection = DriverManager.getConnection(
                "jdbc:h2:mem:planner_golden;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        try (Statement statement = connection.createStatement()) {
            for (String sql : schema()) {
                statement.execute(sql);
            }
            for (String sql : data()) {
                statement.execute(sql);
            }
        }
    }

    @AfterAll
    static void closeFixture() throws Exception {
        if (connection != null) {
            connection.close();
        }
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("goldenCases")
    void generatedSqlMatchesSemanticShapeAndKnownResult(GoldenCase golden) throws Exception {
        PlanResult plan = planner.plan(golden.question());
        assertEquals(plan.sql(), guard.validate(plan.sql()), golden.question());
        for (String fragment : golden.sqlFragments()) {
            assertTrue(plan.sql().contains(fragment), golden.question() + " -> " + plan.sql());
        }
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(plan.sql())) {
            ResultSetMetaData metadata = result.getMetaData();
            Map<String, Integer> columns = new HashMap<>();
            for (int i = 1; i <= metadata.getColumnCount(); i++) {
                columns.put(metadata.getColumnLabel(i).toLowerCase(Locale.ROOT), i);
            }
            Integer valueIndex = columns.get(golden.valueColumn().toLowerCase(Locale.ROOT));
            assertNotNull(valueIndex, () -> "缺少结果列 " + golden.valueColumn() + "; SQL=" + plan.sql());
            Integer keyIndex = golden.keyColumn() == null ? null : columns.get(golden.keyColumn().toLowerCase(Locale.ROOT));
            if (golden.keyColumn() != null) {
                assertNotNull(keyIndex, () -> "缺少分组列 " + golden.keyColumn() + "; SQL=" + plan.sql());
            }
            int rows = 0;
            boolean found = false;
            while (result.next()) {
                rows++;
                boolean selected = golden.keyColumn() == null
                        || golden.key().equals(result.getString(keyIndex));
                if (selected) {
                    Number actual = (Number) result.getObject(valueIndex);
                    assertNotNull(actual, () -> golden.question() + " 的指标结果为 NULL");
                    assertEquals(golden.expected(), actual.doubleValue(), 0.000001, golden.question());
                    found = true;
                }
            }
            assertTrue(found, () -> "未找到金标分组 " + golden.key() + "; SQL=" + plan.sql());
            if (golden.rowCount() != null) {
                assertEquals(golden.rowCount().intValue(), rows, golden.question());
            }
        }
    }

    static Stream<GoldenCase> goldenCases() {
        return Stream.of(
                new GoldenCase("2025年销售总额", null, null, "revenue", 1300, 1),
                new GoldenCase("2025年1月销售收入", null, null, "revenue", 750, 1),
                new GoldenCase("2025-03-01销售额", null, null, "revenue", 100, 1),
                new GoldenCase("2025年订单量", null, null, "orders", 5, 1),
                new GoldenCase("2025年1月订单笔数", null, null, "orders", 2, 1),
                new GoldenCase("2025年1月客单价", null, null, "average_order_value", 375, 1),
                new GoldenCase("2025年1月销售额和订单量", null, null, "revenue", 750, 1),
                new GoldenCase("2025年月度营收趋势", "month", "2025-02", "revenue", 450, 3,
                        "FORMATDATETIME"),
                new GoldenCase("2025年营收环比", "month", "2025-02", "mom_growth_rate", -0.4, 3,
                        "DATEADD('MONTH', -1"),
                new GoldenCase("2025年订单量环比", "month", "2025-02", "mom_growth_rate", 0, 3,
                        "current_month.orders"),
                new GoldenCase("2025年营收同比", "month", "2025-01", "yoy_growth_rate", 6.5, 3,
                        "DATEADD('YEAR', -1"),
                new GoldenCase("2025年订单量同比", "month", "2025-01", "yoy_growth_rate", 1.0, 3,
                        "current_month.orders"),
                new GoldenCase("2025年营收同比和环比", "month", "2025-02", "yoy_growth_rate", 1.25, 3,
                        "mom_growth_rate", "yoy_growth_rate"),
                new GoldenCase("2025年1月各地区销售", "region", "华东", "revenue", 500, 2,
                        "GROUP BY region"),
                new GoldenCase("2025年1月各渠道销售", "channel", "线上", "revenue", 500, 2,
                        "GROUP BY channel"),
                new GoldenCase("2025年1月品类销售", "category", "家居", "revenue", 450, 2,
                        "COUNT(DISTINCT oi.order_id)"),
                new GoldenCase("2025年1月不同渠道营收占比", "channel", "线上", "revenue_share", 2.0 / 3.0, 2,
                        "revenue_share"),
                new GoldenCase("2025年TOP 2地区销售", "region", "华东", "revenue", 950, 2, "LIMIT 2"),
                new GoldenCase("2025年TOP 2渠道销售", "channel", "线上", "revenue", 900, 2, "LIMIT 2"),
                new GoldenCase("2025年TOP 2品类销售", "category", "家居", "revenue", 850, 2, "LIMIT 2"),
                new GoldenCase("2025年1月TOP 2商品排行", "sku", "SKU-B", "revenue", 300, 2,
                        "COUNT(DISTINCT oi.order_id)"),
                new GoldenCase("2025年TOP 2客户消费排行", "name", "Alice", "revenue", 800, 2),
                new GoldenCase("客户分层分析", "segment", "VIP", "customers", 2, 3),
                new GoldenCase("2025年1月折扣率", null, null, "discount_rate", 150.0 / 900.0, 1,
                        "SUM(discount_amount) / SUM(gross_amount)"),
                new GoldenCase("2025年折扣率", null, null, "discount_rate", 240.0 / 1540.0, 1),
                new GoldenCase("2025年复购率", null, null, "repeat_purchase_rate", 0.25, 1,
                        "WITH customer_orders"),
                new GoldenCase("2025年各地区复购率", "region", "华东", "repeat_purchase_rate", 0.5, 3),
                new GoldenCase("2025年目标完成率", "metric_code", "revenue", "completion_rate", 1.2, 2),
                new GoldenCase("2025年目标完成率", "metric_code", "orders", "completion_rate", 0.8, 2),
                new GoldenCase("营销活动效率", "name", "春节", "roi", 0.05, 2, "AS ctr", "AS cpa"),
                new GoldenCase("2025年1月营销活动效率", "name", "春节", "conversion_rate", 0.1, 1,
                        "start_date < DATE '2025-02-01'"),
                new GoldenCase("2025年毛利率", null, null, "gross_margin_rate", 840.0 / 1300.0, 1,
                        "oi.net_amount - oi.quantity * p.cost"),
                new GoldenCase("2025年1月各品类毛利率", "category", "家居", "gross_margin_rate", 330.0 / 450.0, 2),
                new GoldenCase("2025年1月各地区客单价", "region", "华东", "average_order_value", 500, 2),
                new GoldenCase("2025年折扣率月度趋势", "month", "2025-01", "discount_rate", 150.0 / 900.0, 3));
    }

    private static List<String> schema() {
        return List.of(
                "CREATE TABLE customer(id BIGINT PRIMARY KEY, customer_code VARCHAR(30), name VARCHAR(120), "
                        + "segment VARCHAR(30), region VARCHAR(30), city VARCHAR(60), "
                        + "lifetime_value DECIMAL(18,2), created_at DATE)",
                "CREATE TABLE product(id BIGINT PRIMARY KEY, sku VARCHAR(30), name VARCHAR(160), "
                        + "category VARCHAR(60), brand VARCHAR(60), unit_price DECIMAL(18,2), "
                        + "cost DECIMAL(18,2), active BOOLEAN)",
                "CREATE TABLE sales_order(id BIGINT PRIMARY KEY, order_no VARCHAR(40), customer_id BIGINT, "
                        + "order_date DATE, region VARCHAR(30), channel VARCHAR(30), status VARCHAR(30), "
                        + "payment_method VARCHAR(30), currency VARCHAR(3), gross_amount DECIMAL(18,2), "
                        + "discount_amount DECIMAL(18,2), net_amount DECIMAL(18,2), quantity INT, "
                        + "salesperson VARCHAR(80))",
                "CREATE TABLE order_item(id BIGINT PRIMARY KEY, order_id BIGINT, product_id BIGINT, "
                        + "quantity INT, unit_price DECIMAL(18,2), discount DECIMAL(18,2), "
                        + "net_amount DECIMAL(18,2))",
                "CREATE TABLE marketing_campaign(id BIGINT PRIMARY KEY, name VARCHAR(160), channel VARCHAR(40), "
                        + "start_date DATE, end_date DATE, budget DECIMAL(18,2), spend DECIMAL(18,2), "
                        + "impressions BIGINT, clicks BIGINT, conversions BIGINT)",
                "CREATE TABLE daily_metric(id BIGINT PRIMARY KEY, metric_date DATE, metric_code VARCHAR(80), "
                        + "dimension VARCHAR(80), metric_value DECIMAL(20,4), target_value DECIMAL(20,4))");
    }

    private static List<String> data() {
        return List.of(
                "INSERT INTO customer VALUES(1,'C1','Alice','VIP','华东','上海',1000,DATE '2024-01-01')",
                "INSERT INTO customer VALUES(2,'C2','Bob','普通','华南','广州',500,DATE '2024-01-01')",
                "INSERT INTO customer VALUES(3,'C3','Carol','VIP','华东','杭州',800,DATE '2024-01-01')",
                "INSERT INTO customer VALUES(4,'C4','Dan','新客','华北','北京',200,DATE '2024-01-01')",
                "INSERT INTO product VALUES(1,'SKU-A','Alpha','家居','A',60,40,TRUE)",
                "INSERT INTO product VALUES(2,'SKU-B','Beta','数码','B',300,100,TRUE)",
                "INSERT INTO product VALUES(3,'SKU-C','Gamma','家居','C',125,20,TRUE)",
                "INSERT INTO sales_order VALUES(1,'O1',1,DATE '2024-01-05','华东','线上','PAID','CARD','CNY',120,20,100,2,'S')",
                "INSERT INTO sales_order VALUES(2,'O2',1,DATE '2024-02-05','华东','线上','PAID','CARD','CNY',240,40,200,2,'S')",
                "INSERT INTO sales_order VALUES(3,'O3',1,DATE '2025-01-03','华东','线上','PAID','CARD','CNY',600,100,500,3,'S')",
                "INSERT INTO sales_order VALUES(4,'O4',2,DATE '2025-01-15','华南','门店','PAID','CASH','CNY',300,50,250,2,'S')",
                "INSERT INTO sales_order VALUES(5,'O5',1,DATE '2025-02-01','华东','线上','PAID','CARD','CNY',360,60,300,3,'S')",
                "INSERT INTO sales_order VALUES(6,'O6',3,DATE '2025-02-10','华东','门店','PAID','CASH','CNY',180,30,150,1,'S')",
                "INSERT INTO sales_order VALUES(7,'O7',4,DATE '2025-03-01','华北','线上','PAID','CARD','CNY',100,0,100,1,'S')",
                "INSERT INTO order_item VALUES(1,1,1,2,60,20,100)",
                "INSERT INTO order_item VALUES(2,2,1,2,120,40,200)",
                "INSERT INTO order_item VALUES(3,3,1,2,100,0,200)",
                "INSERT INTO order_item VALUES(4,3,2,1,300,0,300)",
                "INSERT INTO order_item VALUES(5,4,3,2,150,50,250)",
                "INSERT INTO order_item VALUES(6,5,1,3,120,60,300)",
                "INSERT INTO order_item VALUES(7,6,2,1,180,30,150)",
                "INSERT INTO order_item VALUES(8,7,3,1,100,0,100)",
                "INSERT INTO marketing_campaign VALUES(1,'春节','线上',DATE '2025-01-01',DATE '2025-02-15',"
                        + "2000,1000,10000,500,50)",
                "INSERT INTO marketing_campaign VALUES(2,'春促','门店',DATE '2025-03-01',DATE '2025-03-31',"
                        + "1000,500,5000,100,10)",
                "INSERT INTO daily_metric VALUES(1,DATE '2025-01-31','revenue','ALL',600,500)",
                "INSERT INTO daily_metric VALUES(2,DATE '2025-01-31','orders','ALL',20,25)");
    }

    private record GoldenCase(String question, String keyColumn, String key, String valueColumn,
            double expected, Integer rowCount, String... sqlFragments) {
        @Override
        public String toString() {
            return question;
        }
    }

}
