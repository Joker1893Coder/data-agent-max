/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskLineageParserTest {

    private final TaskLineageParser parser = new TaskLineageParser(new ObjectMapper(), new QueryGuard());

    @Test
    void extractsOnlyAcceptedReadSqlTableMetadata() {
        TaskLineageParser.TaskLineage lineage = parser.parse(7L, "sales_join", "SQL",
                "{\"sql\":\"SELECT c.id, SUM(o.gross_amount) FROM customer c "
                        + "JOIN sales_order o ON o.customer_id=c.id GROUP BY c.id LIMIT 20\"}");

        assertThat(lineage.sourceTables()).containsExactly("customer", "sales_order");
        assertThat(lineage.queryGuardAccepted()).isTrue();
        assertThat(parser.parse(8L, "python", "PYTHON", "{\"script\":\"print('demo')\"}").sourceTables())
                .isEmpty();
    }

    @Test
    void mutationUnknownTablesAndMalformedDefinitionsAreRejectedWithoutExecution() {
        assertThatThrownBy(() -> parser.validate("SQL", "{\"sql\":\"DELETE FROM customer\"}"))
                .isInstanceOf(QueryGuard.SqlPolicyException.class);
        assertThatThrownBy(() -> parser.validate("SQL", "{\"sql\":\"SELECT * FROM secret_table\"}"))
                .isInstanceOf(QueryGuard.SqlPolicyException.class).hasMessageContaining("白名单");
        assertThatThrownBy(() -> parser.validate("SQL", "not-json"))
                .isInstanceOf(com.alibaba.cloud.ai.dataagent.max.common.ApiException.class)
                .hasMessageContaining("JSON");
    }
}
