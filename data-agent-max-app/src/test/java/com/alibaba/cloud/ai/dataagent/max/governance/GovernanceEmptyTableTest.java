/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.governance;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = { "max.data.seed-enabled=false",
        "spring.datasource.url=jdbc:h2:mem:governance-empty;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@ActiveProfiles("test")
class GovernanceEmptyTableTest {

    @Autowired
    private GovernanceService governance;

    @Test
    void emptyTableIsErrorAndNeverCountsAsPass() {
        var rule = governance.createRule(new GovernanceService.RuleInput(null, "public", "sales_order", "空表空值率",
                "NULL_RATIO", "column=customer_id", BigDecimal.ZERO, "WARN", "QA", true));
        long id = ((Number) rule.get("id")).longValue();
        var evaluation = governance.evaluate(id);
        assertThat(evaluation.get("errors")).isEqualTo(1);
        assertThat(evaluation.get("passed")).isEqualTo(0);
        assertThat(governance.results(id, 1).get(0).get("status")).isEqualTo("ERROR");
        assertThat(governance.overview().get("passRateDenominator")).isEqualTo(0L);
    }
}
