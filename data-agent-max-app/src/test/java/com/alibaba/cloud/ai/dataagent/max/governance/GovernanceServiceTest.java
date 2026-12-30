/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.governance;

import java.math.BigDecimal;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:governance-service;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@ActiveProfiles("test")
class GovernanceServiceTest {

    @Autowired
    private GovernanceService governance;

    @Test
    void demoCatalogHasRichDomainsTermsAndQualityHistory() {
        Map<String, Object> overview = governance.overview();
        assertThat(overview.get("domains")).isEqualTo(8L);
        assertThat(overview.get("terms")).isEqualTo(80L);
        assertThat(overview.get("rules")).isEqualTo(50L);
        assertThat(governance.results(null, 200)).hasSize(150);
        assertThat(governance.glossary("净销售额", null)).isNotEmpty();
        assertThat(overview.get("passRateDenominator")).isNotNull();
    }

    @Test
    void domainGlossaryAndAllQualityTemplatesWorkEndToEnd() {
        var domain = governance.createDomain(new GovernanceService.DomainInput("it_domain", "集成测试域", "测试", "QA",
                "NORMAL"));
        long domainId = ((Number) domain.get("id")).longValue();
        var term = governance.createGlossary(new GovernanceService.GlossaryInput(domainId, "it_term", "集成术语", "定义",
                "同义词", "sales_order.net_amount", "QA", true));
        assertThat(term.get("certified")).isEqualTo(true);

        String[] types = { "NULL_RATIO", "DUPLICATE_KEY", "NEGATIVE_AMOUNT", "FRESHNESS", "ROW_COUNT" };
        String[] expressions = { "column=customer_id", "column=order_no", "column=net_amount", "column=order_date",
                "minRows=1" };
        for (int i = 0; i < types.length; i++) {
            var rule = governance.createRule(new GovernanceService.RuleInput(null, "public", "sales_order",
                    "集成质量规则" + types[i], types[i], expressions[i], BigDecimal.ONE, "WARN", "QA", true));
            long id = ((Number) rule.get("id")).longValue();
            Map<String, Object> result = governance.evaluate(id);
            assertThat(result.get("evaluated")).isEqualTo(1);
            assertThat(result.get("errors")).isEqualTo(0);
            assertThat(governance.results(id, 1)).hasSize(1);
            governance.deleteRule(id);
        }
        governance.deleteGlossary(((Number) term.get("id")).longValue());
        governance.deleteDomain(domainId);
    }

    @Test
    void arbitraryExpressionsAndMissingAssetsAreRejected() {
        assertThatThrownBy(() -> governance.createRule(new GovernanceService.RuleInput(null, "public", "sales_order",
                "恶意规则", "NULL_RATIO", "column=customer_id;DROP TABLE app_user", BigDecimal.ZERO, "WARN", "QA",
                true))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> governance.createRule(new GovernanceService.RuleInput(null, "public", "app_user",
                "越权表", "ROW_COUNT", "minRows=1", BigDecimal.ONE, "WARN", "QA", true)))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void qualityResultPagesAreExactFilteredAndLegacyCompatible() {
        PageResponse<Map<String, Object>> second = governance.results(null, PageRequest.of(2, 20));
        assertThat(second.total()).isEqualTo(150);
        assertThat(second.totalPages()).isEqualTo(8);
        assertThat(second.items()).hasSize(20);
        assertThat(second.items().get(0).get("id")).isEqualTo(130L);
        assertThat(governance.results(null, PageRequest.of(8, 20)).items()).hasSize(10);

        PageResponse<Map<String, Object>> filtered = governance.results(1L, PageRequest.of(1, 2));
        assertThat(filtered.total()).isEqualTo(3);
        assertThat(filtered.totalPages()).isEqualTo(2);
        assertThat(filtered.items()).extracting(row -> row.get("ruleId")).containsExactly(1L, 1L);

        PageResponse<Map<String, Object>> beyond = governance.results(1L, PageRequest.of(9, 2));
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(3);
        assertThat(governance.results(null, 7)).hasSize(7);
    }
}
