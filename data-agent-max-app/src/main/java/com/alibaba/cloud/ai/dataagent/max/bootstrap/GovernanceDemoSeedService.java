/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Idempotent governance examples. They are explicitly marked as DEMO content. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class GovernanceDemoSeedService implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    public GovernanceDemoSeedService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedDomains();
        seedGlossary();
        seedRules();
        seedResults();
    }

    private void seedDomains() {
        if (count("governance_domain") > 0) {
            return;
        }
        String[][] domains = {
                { "sales", "销售交易域", "订单、净收入、折扣、渠道与区域经营分析", "销售数据团队" },
                { "customer", "客户资产域", "客户主数据、分层、生命周期价值与复购", "客户运营团队" },
                { "product", "商品供应域", "商品、品类、品牌与销售明细", "供应链数据团队" },
                { "marketing", "营销增长域", "营销活动、投放、点击和转化效率", "增长分析团队" },
                { "finance", "财务核算域", "管理口径收入、成本与毛利分析", "财务数据团队" },
                { "risk", "风险合规域", "敏感分级、权限与合规审计", "风险合规团队" },
                { "operations", "平台运营域", "质量、血缘、元数据与平台运行指标", "数据平台团队" },
                { "external", "外部数据域", "外部合作方及数据湖交换数据", "数据合作团队" }
        };
        for (int i = 0; i < domains.length; i++) {
            String[] d = domains[i];
            jdbc.update("INSERT INTO governance_domain(id,code,name,description,owner,criticality) VALUES(?,?,?,?,?,?)",
                    i + 1, d[0], d[1], d[2] + "（DEMO）", d[3], i == 4 || i == 5 ? "HIGH" : "NORMAL");
        }
    }

    private void seedGlossary() {
        if (count("governance_glossary") > 0) {
            return;
        }
        String[] terms = { "净销售额", "订单量", "平均客单价", "折扣率", "复购客户数", "区域收入", "渠道转化率",
                "商品毛利率", "客户生命周期价值", "目标完成率" };
        for (int i = 1; i <= 80; i++) {
            long domainId = (i - 1) % 8 + 1;
            String term = terms[(i - 1) % terms.length];
            jdbc.update("INSERT INTO governance_glossary(id,domain_id,term_code,term_name,definition,synonyms,"
                    + "physical_mapping,owner,certified) VALUES(?,?,?,?,?,?,?,?,?)", i, domainId,
                    "term_" + String.format("%03d", i), term + " v" + ((i - 1) / terms.length + 1),
                    term + "的认证业务口径（DEMO）。按订单业务日期聚合，需结合语义指标和数据域负责人复核。",
                    "收入,营收,订单,销售,分析", "sales_order.net_amount / semantic_metric",
                    "数据治理组", i % 3 != 0);
        }
    }

    private void seedRules() {
        if (count("governance_quality_rule") > 0) {
            return;
        }
        String[] types = { "NULL_RATIO", "DUPLICATE_KEY", "NEGATIVE_AMOUNT", "FRESHNESS", "ROW_COUNT" };
        String[] columns = { "customer_id", "order_no", "net_amount", "order_date", "*" };
        for (int i = 1; i <= 50; i++) {
            int type = (i - 1) % 5;
            String status = i % 10 == 0 ? null : i % 10 < 7 ? "PASS" : i % 10 < 9 ? "FAIL" : "ERROR";
            BigDecimal threshold = switch (types[type]) {
                case "NULL_RATIO" -> BigDecimal.valueOf(0.10);
                case "FRESHNESS" -> BigDecimal.valueOf(720);
                default -> BigDecimal.valueOf(type == 4 ? 1 : 0);
            };
            String expression = switch (types[type]) {
                case "NULL_RATIO" -> "column=customer_id";
                case "DUPLICATE_KEY" -> "column=order_no";
                case "NEGATIVE_AMOUNT" -> "column=net_amount";
                case "FRESHNESS" -> "column=order_date";
                default -> "minRows=1";
            };
            jdbc.update("INSERT INTO governance_quality_rule(id,datasource_id,database_name,table_name,rule_name,"
                    + "rule_type,expression,threshold_value,severity,owner,enabled,last_status,last_value,last_run_at) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)", i, null, "public", "sales_order",
                    types[type] + " 销售订单质量规则 " + i, types[type], expression, threshold,
                    i % 7 == 0 ? "ERROR" : "WARN", "数据治理组", true, status,
                    status == null ? null : threshold, status == null ? null : LocalDateTime.now().minusDays(i % 30));
        }
    }

    private void seedResults() {
        if (count("governance_quality_result") > 0) {
            return;
        }
        List<Object[]> rows = new ArrayList<>(150);
        for (int i = 1; i <= 150; i++) {
            long ruleId = (i - 1) % 50 + 1;
            String status = i % 11 == 0 ? "ERROR" : i % 4 == 0 ? "FAIL" : "PASS";
            rows.add(new Object[] { i, ruleId, status, BigDecimal.valueOf(i % 7),
                    "DEMO 质量评估历史，状态为 " + status, 5 + i % 90, LocalDateTime.now().minusDays(i % 45) });
        }
        jdbc.batchUpdate("INSERT INTO governance_quality_result(id,rule_id,status,actual_value,message,duration_ms,"
                + "created_at) VALUES(?,?,?,?,?,?,?)", rows);
    }

    private long count(String table) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0 : count;
    }
}
