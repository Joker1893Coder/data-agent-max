/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlExtractorTest {

    private final SqlExtractor extractor = new SqlExtractor(new ObjectMapper());
    private final SqlGuard guard = new SqlGuard();

    @Test
    void extractsOpenAiContentAndFencedSqlJson() {
        String body = "{\"choices\":[{\"message\":{\"content\":\"```json\\n"
                + "{\\\"sql\\\":\\\"SELECT SUM(net_amount) AS revenue FROM sales_order\\\","
                + "\\\"answer\\\":\\\"销售汇总\\\"}\\n```\"}}]}";
        String content = extractor.extractChatContent(body);
        ModelOutput output = extractor.extractPlan(content);
        assertEquals("销售汇总", output.answer());
        assertEquals("SELECT SUM(net_amount) AS revenue FROM sales_order LIMIT 1000",
                guard.validate(output.sql()));
    }

    @Test
    void supportsTextArrayContentAndJsonPreamble() throws Exception {
        String content = "{\"sql\":\"SELECT 1 AS ok\"}";
        String body = new ObjectMapper().writeValueAsString(Map.of("choices", List.of(Map.of("message",
                Map.of("content", List.of(Map.of("type", "text", "text", content)))))));
        ModelOutput output = extractor.extractPlan(extractor.extractChatContent(body));
        assertEquals("SELECT 1 AS ok LIMIT 1000", guard.validate(output.sql()));

        ModelOutput withPreamble = extractor.extractPlan("结果如下 {\"sql\":\"SELECT 2 AS ok\",\"answer\":\"测试\"}");
        assertEquals("测试", withPreamble.answer());
    }

    @Test
    void rejectsRawSqlMalformedJsonAndMissingChoices() {
        assertThrows(ModelClientException.class, () -> extractor.extractPlan("SELECT * FROM sales_order"));
        assertThrows(ModelClientException.class, () -> extractor.extractPlan("{\"answer\":\"没有 SQL\"}"));
        assertThrows(ModelClientException.class, () -> extractor.extractChatContent("{\"choices\":[]}"));
        assertThrows(ModelClientException.class, () -> extractor.extractChatContent("not-json"));
    }

    @Test
    void guardRejectsWritesMultipleStatementsAndLargeLimits() {
        assertThrows(IllegalArgumentException.class, () -> guard.validate("DELETE FROM sales_order"));
        assertThrows(IllegalArgumentException.class,
                () -> guard.validate("SELECT 1; DROP TABLE sales_order"));
        assertThrows(IllegalArgumentException.class,
                () -> guard.validate("SELECT * FROM sales_order FOR UPDATE"));
        assertThrows(IllegalArgumentException.class,
                () -> guard.validate("SELECT * INTO backup_orders FROM sales_order"));
        assertEquals("SELECT * FROM sales_order LIMIT 1000 OFFSET 5",
                guard.validate("SELECT * FROM sales_order LIMIT 9000 OFFSET 5"));
        assertEquals("WITH x AS (SELECT 1 AS n) SELECT n FROM x LIMIT 1000",
                guard.validate("WITH x AS (SELECT 1 AS n) SELECT n FROM x;"));
        assertTrue(guard.validate("SELECT * FROM sales_order -- readonly\n LIMIT 10").endsWith("LIMIT 10"));
    }

}
