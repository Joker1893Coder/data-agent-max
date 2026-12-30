/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.query;

import java.util.stream.Stream;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryGuardTest {

    private final QueryGuard guard = new QueryGuard();
    private final CurrentUser admin = new CurrentUser(1L, "admin", "Admin", "ADMIN", "*");
    private final CurrentUser regional = new CurrentUser(3L, "viewer", "Viewer", "VIEWER", "华东");

    @Test
    void acceptsReadOnlyBusinessQuery() {
        QueryGuard.Inspection result = guard.inspect("SELECT region,SUM(net_amount) FROM sales_order GROUP BY region");
        assertThat(result.tables()).containsExactly("sales_order");
        assertThat(result.risks()).isNotEmpty();
    }

    @Test
    void acceptsAllowListedCte() {
        QueryGuard.Inspection result = guard.inspect("WITH x AS (SELECT * FROM sales_order) SELECT * FROM x");
        assertThat(result.tables()).containsExactly("sales_order");
    }

    @ParameterizedTest
    @ValueSource(strings = { "DELETE FROM sales_order", "SELECT * FROM sales_order; DROP TABLE sales_order",
            "SELECT * FROM app_user", "SELECT * FROM information_schema.tables", "UPDATE sales_order SET quantity=1",
            "SELECT * FROM sales_order -- comment", "SELECT * FROM sales_order FOR UPDATE",
            "WITH x AS (DELETE FROM sales_order) SELECT * FROM x", "CALL SLEEP(5)",
            "SELECT * FROM sales_order/*x*/", "SELECT u.password_hash FROM customer c, app_user u LIMIT 1",
            "SELECT s.net_amount FROM customer c, sales_order s LIMIT 10",
            "SELECT * FROM customer c JOIN \"app_user\" u ON TRUE",
            "SELECT FILE_READ('C:/Windows/win.ini','UTF-8') FROM customer LIMIT 1",
            "SELECT CSVWRITE('max-pwn.csv','SELECT 1') FROM customer LIMIT 1",
            "SELECT * INTO backup_orders FROM sales_order", "SELECT * FROM (sales_order)" })
    void rejectsUnsafeSql(String sql) {
        assertThatThrownBy(() -> guard.inspect(sql)).isInstanceOf(QueryGuard.SqlPolicyException.class);
    }

    @Test
    void scopesAllRegionalTablesBeforeAggregation() {
        String scoped = guard.applyPolicy("SELECT SUM(o.net_amount) FROM sales_order o JOIN customer c ON c.id=o.customer_id",
                regional, 1000);
        assertThat(scoped).contains("SELECT * FROM sales_order WHERE region IN ('华东')");
        assertThat(scoped).contains("SELECT * FROM customer WHERE region IN ('华东')");
        assertThat(scoped).endsWith("LIMIT 1000");
    }

    @Test
    void scopesOrderItemsThroughOrders() {
        String scoped = guard.applyPolicy("SELECT SUM(net_amount) FROM order_item", regional, 25);
        assertThat(scoped).contains("order_id IN (SELECT id FROM sales_order WHERE region IN ('华东'))");
        assertThat(scoped).endsWith("LIMIT 25");
    }

    @Test
    void capsRequestedRowsAndDoesNotAffectAdminData() {
        String sql = guard.applyPolicy("SELECT * FROM product", admin, 999999);
        assertThat(sql).endsWith("LIMIT 1000");
        assertThat(sql).doesNotContain("region IN");
    }

    @Test
    void rejectsInvalidScopeConfiguration() {
        CurrentUser malicious = new CurrentUser(9L, "bad", "Bad", "VIEWER", "华东') OR 1=1 --");
        assertThatThrownBy(() -> guard.applyPolicy("SELECT * FROM sales_order", malicious, 10))
                .isInstanceOf(QueryGuard.SqlPolicyException.class);
    }
}
