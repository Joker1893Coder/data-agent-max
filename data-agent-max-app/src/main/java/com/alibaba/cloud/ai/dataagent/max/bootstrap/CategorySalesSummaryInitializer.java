/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Builds the small, source-derived category/day aggregate used by bounded drilldown queries. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 50)
public class CategorySalesSummaryInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CategorySalesSummaryInitializer.class);

    private final JdbcTemplate jdbc;

    public CategorySalesSummaryInitializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments args) {
        refreshIfEmpty();
    }

    public long refreshIfEmpty() {
        Long existing = jdbc.queryForObject("SELECT COUNT(*) FROM category_sales_daily", Long.class);
        if (existing != null && existing > 0) {
            return existing;
        }
        jdbc.update("INSERT INTO category_sales_daily(metric_date,category,region,revenue,orders) "
                + "SELECT so.order_date,p.category,so.region,COALESCE(SUM(oi.net_amount),0),COUNT(DISTINCT so.id) "
                + "FROM order_item oi JOIN sales_order so ON so.id=oi.order_id JOIN product p ON p.id=oi.product_id "
                + "GROUP BY so.order_date,p.category,so.region");
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM category_sales_daily", Long.class);
        log.info("Category/day sales aggregate initialized with {} rows from order items", count);
        return count == null ? 0 : count;
    }
}
