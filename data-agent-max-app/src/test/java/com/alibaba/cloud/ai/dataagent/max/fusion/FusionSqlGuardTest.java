/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.fusion;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FusionSqlGuardTest {

    private final FusionSqlGuard guard = new FusionSqlGuard();

    @Test
    void allowsBoundedOrdinarySelectWithAndSetOperations() {
        assertThat(guard.inspect("SELECT id,sum(amount) FROM sales_order GROUP BY id ORDER BY id LIMIT 20"))
                .isEqualTo("SELECT id,sum(amount) FROM sales_order GROUP BY id ORDER BY id LIMIT 20");
        assertThat(guard.inspect("WITH recent AS (SELECT id,region FROM sales_order) "
                + "SELECT id FROM recent WHERE region='华东'")).startsWith("WITH recent AS");
        assertThat(guard.inspect("SELECT id FROM customer UNION SELECT id FROM sales_order"))
                .contains("UNION");
        assertThat(guard.inspect("SELECT id FROM customer;")).isEqualTo("SELECT id FROM customer");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE FROM customer",
            "SELECT * FROM customer; SELECT * FROM sales_order",
            "SELECT * FROM customer -- hidden comment",
            "SELECT * FROM customer /* hidden comment */",
            "SELECT * FROM information_schema.tables",
            "SELECT * FROM pg_catalog.pg_tables",
            "SELECT * FROM pg_toast.pg_toast_1234",
            "SELECT * FROM pg_temp_3.hidden",
            "SELECT * FROM sys.tables",
            "SELECT * FROM mysql.user",
            "SELECT * FROM performance_schema.session_status",
            "SELECT pg_sleep(1)",
            "SELECT sleep(5)",
            "SELECT pg_read_file('/etc/passwd')",
            "SELECT sys_eval('id')",
            "SELECT load_file('/etc/passwd')",
            "SELECT * INTO backup FROM customer",
            "SELECT * FROM customer INTO OUTFILE '/tmp/extract.csv'",
            "SELECT * FROM customer INTO DUMPFILE '/tmp/extract.bin'",
            "SELECT * FROM generate_series(1,10)",
            "SELECT * FROM customer FOR UPDATE",
            "WITH RECURSIVE x AS (SELECT id FROM customer) SELECT * FROM x",
            "VALUES (1)",
            "SELECT * FROM customer CROSS JOIN sales_order",
            "SELECT * FROM customer NATURAL JOIN sales_order",
            "SELECT nextval('customer_seq')",
            "SELECT * FROM (VALUES (1)) AS v(id)",
            "SHOW TABLES",
            "WITH x AS (DELETE FROM customer) SELECT 1"
    })
    void rejectsDangerousOrUnboundedAst(String sql) {
        assertThatThrownBy(() -> guard.inspect(sql)).isInstanceOf(ApiException.class);
    }
}
