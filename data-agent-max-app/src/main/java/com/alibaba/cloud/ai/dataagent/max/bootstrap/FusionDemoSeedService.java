/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Registers only the current local H2 datasource. No external connection or success claim is made. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE - 20)
public class FusionDemoSeedService implements ApplicationRunner {

    public static final String CUSTOMER_DATASET = "DEMO 客户维度（当前 H2 只读）";

    public static final String ORDER_DATASET = "DEMO 销售订单（当前 H2 只读）";

    private static final String CUSTOMER_SQL = "SELECT id AS customer_id,name,segment,region,city FROM customer ORDER BY id";

    private static final String ORDER_SQL = "SELECT id AS order_id,customer_id,order_no,order_date,region,channel,"
            + "net_amount FROM sales_order ORDER BY id";

    private final JdbcTemplate jdbc;

    private final String datasourceUrl;

    public FusionDemoSeedService(JdbcTemplate jdbc, @Value("${spring.datasource.url}") String datasourceUrl) {
        this.jdbc = jdbc;
        this.datasourceUrl = datasourceUrl;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments args) {
        List<Long> datasources = jdbc.queryForList("SELECT id FROM datasource_config "
                + "WHERE db_type='H2' AND jdbc_url=? AND enabled=TRUE ORDER BY id", Long.class, datasourceUrl);
        List<Long> owners = jdbc.queryForList("SELECT id FROM app_user WHERE username='admin' AND enabled=TRUE ORDER BY id",
                Long.class);
        if (datasources.isEmpty() || owners.isEmpty()) {
            return;
        }
        seed(datasources.get(0), owners.get(0), CUSTOMER_DATASET, CUSTOMER_SQL);
        seed(datasources.get(0), owners.get(0), ORDER_DATASET, ORDER_SQL);
    }

    private void seed(long datasourceId, long ownerId, String name, String sql) {
        List<Long> existing = jdbc.queryForList("SELECT id FROM fusion_dataset WHERE owner_id=? "
                + "AND (name=? OR (datasource_id=? AND sql_text=?))", Long.class, ownerId, name, datasourceId, sql);
        if (!existing.isEmpty()) {
            return;
        }
        jdbc.update("INSERT INTO fusion_dataset(datasource_id,name,sql_text,owner_id,enabled) VALUES(?,?,?,?,TRUE)",
                datasourceId, name, sql, ownerId);
    }
}
