/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

class CategorySalesSummaryInitializerTest {

    private JdbcTemplate jdbc;

    private CategorySalesSummaryInitializer initializer;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", ""));
        jdbc.execute("CREATE TABLE product(id BIGINT PRIMARY KEY,category VARCHAR(60))");
        jdbc.execute("CREATE TABLE sales_order(id BIGINT PRIMARY KEY,order_date DATE,region VARCHAR(30))");
        jdbc.execute("CREATE TABLE order_item(id BIGINT PRIMARY KEY,order_id BIGINT,product_id BIGINT,"
                + "net_amount DECIMAL(18,2))");
        jdbc.execute("CREATE TABLE category_sales_daily(metric_date DATE,category VARCHAR(60),region VARCHAR(30),"
                + "revenue DECIMAL(20,4),orders BIGINT,PRIMARY KEY(metric_date,category,region))");
        jdbc.update("INSERT INTO product VALUES(1,'A'),(2,'B')");
        jdbc.update("INSERT INTO sales_order VALUES(1,DATE '2025-07-01','华东'),(2,DATE '2025-07-02','华南')");
        jdbc.update("INSERT INTO order_item VALUES(1,1,1,100.00),(2,1,2,50.00),(3,2,1,70.00)");
        initializer = new CategorySalesSummaryInitializer(jdbc);
    }

    @Test
    void buildsRealRegionalAggregatesIdempotentlyAndKeepsRls() {
        assertThat(initializer.refreshIfEmpty()).isEqualTo(3);
        assertThat(initializer.refreshIfEmpty()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT SUM(revenue) FROM category_sales_daily WHERE category='A'",
                BigDecimal.class)).isEqualByComparingTo("170.00");
        assertThat(jdbc.queryForObject("SELECT SUM(orders) FROM category_sales_daily WHERE region='华东'",
                Long.class)).isEqualTo(2);
        String scoped = new QueryGuard().applyPolicy("SELECT category,SUM(revenue) FROM category_sales_daily "
                + "GROUP BY category", new CurrentUser(1L, "analyst", "Analyst", "ANALYST", "华东"), 100);
        assertThat(scoped).contains("category_sales_daily WHERE region IN ('华东')");
    }
}
