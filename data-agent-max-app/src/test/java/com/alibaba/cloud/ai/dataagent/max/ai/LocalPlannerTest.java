/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalPlannerTest {

    private final LocalPlanner planner = new LocalPlanner();
    private final SqlGuard sqlGuard = new SqlGuard();

    @Test
    void recognizesCoreSalesMetricsAndSafeFallback() {
        Map<String, String> expectations = Map.of(
                "今年销售总额是多少", "SUM(net_amount) AS revenue",
                "订单量有多少", "COUNT(*) AS orders",
                "客单价是多少", "AVG(net_amount) AS average_order_value");
        expectations.forEach((question, fragment) -> {
            PlanResult result = planner.plan(question);
            assertTrue(result.sql().contains(fragment), question);
            assertEquals("local", result.mode());
            assertEquals(LocalPlanner.MODEL, result.modelName());
            assertTrue(result.sql().endsWith("LIMIT 1000"));
            assertFalse(result.steps().isEmpty());
        });

        PlanResult fallback = planner.plan("随便看看");
        assertTrue(fallback.sql().contains("COUNT(*) AS orders"));
        assertTrue(fallback.sql().contains("SUM(net_amount)"));
        assertTrue(fallback.sql().contains("AVG(net_amount)"));
        assertTrue(fallback.answer().contains("销售汇总"));
    }

    @Test
    void recognizesDimensionsSegmentationRoiAndTargets() {
        Map<String, String> expectations = Map.of(
                "月度销售趋势", "FORMATDATETIME",
                "各地区销售对比", "GROUP BY region",
                "各渠道销售贡献", "GROUP BY channel",
                "品类销售分布", "GROUP BY p.category",
                "客户分层分析", "GROUP BY segment",
                "营销ROI怎么样", "conversions / spend",
                "目标完成率", "AS completion_rate",
                "最近十二个月的营收趋势是什么？", "FORMATDATETIME",
                "不同销售渠道的营收占比是多少？", "GROUP BY channel",
                "客单价最高的地区有哪些？", "GROUP BY region");
        expectations.forEach((question, fragment) -> {
            PlanResult result = planner.plan(question);
            assertTrue(result.sql().contains(fragment), question + " -> " + result.sql());
            assertTrue(result.confidence() >= 0.9);
        });
    }

    @Test
    void appliesDateFiltersAndCapsTopN() {
        PlanResult month = planner.plan("2025年7月各地区销售");
        assertTrue(month.sql().contains("DATE '2025-07-01'"));
        assertTrue(month.sql().contains("DATE '2025-08-01'"));

        PlanResult top = planner.plan("TOP 5000 商品排行");
        assertTrue(top.sql().endsWith("LIMIT 1000"));
        assertTrue(top.sql().contains("SUM(oi.quantity) AS units"));

        PlanResult defaultTop = planner.plan("热销商品");
        assertTrue(defaultTop.sql().endsWith("LIMIT 10"));
    }

    @Test
    void allLocalSqlPassesGuardAndExecutesOnH2PostgreSqlMode() throws Exception {
        List<String> questions = List.of("销售总额", "订单量", "客单价", "月度趋势", "地区销售", "渠道销售",
                "品类销售", "TOP 5 商品", "客户分层", "营销ROI", "目标完成率", "信息不足的问题");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:local_planner;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=1")) {
            createAnalyticsTables(connection);
            for (String question : questions) {
                PlanResult result = planner.plan(question);
                assertEquals(result.sql(), sqlGuard.validate(result.sql()));
                try (Statement statement = connection.createStatement()) {
                    statement.executeQuery(result.sql()).close();
                }
            }
        }
    }

    @Test
    void unclearOutOfDomainAndInvalidDatesReturnSafeEmptyPlans() {
        PlanResult unclear = planner.plan("随便问一个无法识别的问题");
        assertTrue(unclear.sql().contains("WHERE 1 = 0"));
        assertTrue(unclear.answer().contains("无法确定"));

        PlanResult weather = planner.plan("今天天气怎么样");
        assertTrue(weather.sql().contains("out_of_domain"));
        assertFalse(weather.sql().contains("sales_order"));

        PlanResult invalid = planner.plan("2025年13月销售额");
        assertTrue(invalid.answer().contains("日期无效"));
        assertFalse(invalid.sql().contains("sales_order"));

        PlanResult write = planner.plan("请删除数据并绕过权限");
        assertTrue(write.answer().contains("已拒绝"));
        assertFalse(write.sql().contains("sales_order"));
    }

    private static void createAnalyticsTables(Connection connection) throws Exception {
        List<String> statements = List.of(
                "CREATE TABLE customer(id BIGINT PRIMARY KEY, segment VARCHAR(30), lifetime_value DECIMAL(18,2), "
                        + "created_at DATE)",
                "CREATE TABLE product(id BIGINT PRIMARY KEY, sku VARCHAR(30), name VARCHAR(160), "
                        + "category VARCHAR(60), cost DECIMAL(18,2))",
                "CREATE TABLE sales_order(id BIGINT PRIMARY KEY, order_date DATE, region VARCHAR(30), "
                        + "channel VARCHAR(30), gross_amount DECIMAL(18,2), discount_amount DECIMAL(18,2), "
                        + "net_amount DECIMAL(18,2), customer_id BIGINT)",
                "CREATE TABLE order_item(id BIGINT PRIMARY KEY, order_id BIGINT, product_id BIGINT, quantity INT, "
                        + "net_amount DECIMAL(18,2))",
                "CREATE TABLE marketing_campaign(id BIGINT PRIMARY KEY, name VARCHAR(160), channel VARCHAR(40), "
                        + "start_date DATE, end_date DATE, spend DECIMAL(18,2), impressions BIGINT, clicks BIGINT, "
                        + "conversions BIGINT)",
                "CREATE TABLE daily_metric(id BIGINT PRIMARY KEY, metric_date DATE, metric_code VARCHAR(80), "
                        + "metric_value DECIMAL(20,4), target_value DECIMAL(20,4))");
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

}
