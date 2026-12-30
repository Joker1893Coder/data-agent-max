/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptBuilderTest {

    @Test
    void includesOnlyWhitelistEnabledMetricsAndVerifiedExamples() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:prompt_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"));
        jdbcTemplate.execute("CREATE TABLE semantic_metric(code VARCHAR(80), name VARCHAR(100), "
                + "expression VARCHAR(1000), dimensions VARCHAR(1000), description VARCHAR(1000), enabled BOOLEAN)");
        jdbcTemplate.execute("CREATE TABLE query_example(id BIGINT, question VARCHAR(1000), sql_text CLOB, "
                + "verified BOOLEAN, usage_count INT)");
        jdbcTemplate.update("INSERT INTO semantic_metric VALUES('revenue','销售额','SUM(net_amount)',"
                + "'region,channel','净销售额',TRUE)");
        jdbcTemplate.update("INSERT INTO semantic_metric VALUES('disabled','禁用指标','SUM(1)',NULL,NULL,FALSE)");
        jdbcTemplate.update("INSERT INTO query_example VALUES(1,'查销售额','SELECT SUM(net_amount) FROM sales_order',TRUE,2)");
        jdbcTemplate.update("INSERT INTO query_example VALUES(2,'未验证','SELECT * FROM app_user',FALSE,0)");

        String prompt = new PromptBuilder(jdbcTemplate).buildSystemPrompt();
        assertTrue(prompt.contains("sales_order"));
        assertTrue(prompt.contains("SUM(net_amount)"));
        assertTrue(prompt.contains("查销售额"));
        assertFalse(prompt.contains("禁用指标"));
        assertFalse(prompt.contains("未验证"));
        assertFalse(prompt.contains("SELECT * FROM app_user"));
        assertTrue(prompt.contains("只返回一个 JSON 对象"));
    }

    @Test
    void selectsMetricsAndExamplesByQuestionRelevance() {
        JdbcTemplate jdbc = fixture();
        jdbc.update("INSERT INTO semantic_metric VALUES('discount','折扣率','SUM(discount_amount)/SUM(gross_amount)',"
                + "'region','整体折扣',TRUE)");
        jdbc.update("INSERT INTO semantic_metric VALUES('zz_never_include','完全无关指标','SUM(1)',NULL,NULL,TRUE)");
        jdbc.update("INSERT INTO query_example VALUES(1,'折扣率专项示例',"
                + "'SELECT SUM(discount_amount)/SUM(gross_amount) AS discount_rate FROM sales_order',TRUE,1)");
        jdbc.update("INSERT INTO query_example VALUES(2,'无关高用量示例','SELECT 999 AS unrelated',TRUE,999)");

        String prompt = new PromptBuilder(jdbc).buildSystemPrompt("2025年各地区折扣率");
        assertTrue(prompt.contains("折扣率专项示例"));
        assertTrue(prompt.contains("整体折扣"));
        assertFalse(prompt.contains("无关高用量示例"));
        assertFalse(prompt.contains("zz_never_include"));
    }

    @Test
    void systemPromptHasHardCharacterBudget() {
        JdbcTemplate jdbc = fixture();
        jdbc.update("INSERT INTO semantic_metric VALUES('discount','折扣率','SUM(discount_amount)',NULL,NULL,TRUE)");
        jdbc.update("INSERT INTO query_example VALUES(1,'折扣率超长示例','" + "x".repeat(40_000) + "',TRUE,1)");
        String prompt = new PromptBuilder(jdbc).buildSystemPrompt("折扣率");
        assertTrue(prompt.length() <= PromptBuilder.MAX_SYSTEM_PROMPT_CHARS);
    }

    private static JdbcTemplate fixture() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:prompt_" + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"));
        jdbcTemplate.execute("CREATE TABLE semantic_metric(code VARCHAR(80), name VARCHAR(100), "
                + "expression CLOB, dimensions VARCHAR(1000), description VARCHAR(1000), enabled BOOLEAN)");
        jdbcTemplate.execute("CREATE TABLE query_example(id BIGINT, question VARCHAR(1000), sql_text CLOB, "
                + "verified BOOLEAN, usage_count INT)");
        return jdbcTemplate;
    }

}
