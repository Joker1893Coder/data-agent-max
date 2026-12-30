/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

class AuditControllerPaginationTest {

    private AuditController controller;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE app_user(id BIGINT PRIMARY KEY,display_name VARCHAR(100))");
        jdbc.execute("CREATE TABLE query_audit(id BIGINT PRIMARY KEY,trace_id VARCHAR(36),user_id BIGINT,"
                + "question VARCHAR(1000),sql_text VARCHAR(2000),status VARCHAR(20),row_count BIGINT,"
                + "duration_ms BIGINT,model_provider VARCHAR(50),error_message VARCHAR(1000),created_at TIMESTAMP)");
        jdbc.update("INSERT INTO app_user VALUES(1,'Admin')");
        for (int i = 1; i <= 25; i++) {
            jdbc.update("INSERT INTO query_audit VALUES(?,?,?,?,?,?,?,?,?,?,?)", i, UUID.randomUUID().toString(), 1,
                    i % 2 == 0 ? "needle " + i : "other " + i, "SELECT " + i, i % 5 == 0 ? "FAILED" : "SUCCESS",
                    i, 10, "test", null, LocalDateTime.now());
        }
        controller = new AuditController(jdbc, new ObjectMapper());
        AuthContext.set(new AuthenticatedSession(new CurrentUser(1L, "admin", "Admin", "ADMIN", "*"), "csrf", null));
    }

    @AfterEach
    void clearAuthentication() {
        AuthContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void pagesHaveExactTotalsAndOutOfRangePagesAreEmpty() {
        PageResponse<Map<String, Object>> second = (PageResponse<Map<String, Object>>) controller
                .audit(100, "", "", 2, 10).data();
        assertThat(second.page()).isEqualTo(2);
        assertThat(second.size()).isEqualTo(10);
        assertThat(second.total()).isEqualTo(25);
        assertThat(second.totalPages()).isEqualTo(3);
        assertThat(second.items()).hasSize(10);
        assertThat(second.items().get(0).get("id")).isEqualTo(15L);
        assertThat(second.items().get(9).get("id")).isEqualTo(6L);

        PageResponse<Map<String, Object>> beyond = (PageResponse<Map<String, Object>>) controller
                .audit(100, "", "", 99, 10).data();
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(25);
        assertThat(beyond.totalPages()).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void filtersApplyToBothItemsAndCountAndLegacyStaysAnArray() {
        PageResponse<Map<String, Object>> filtered = (PageResponse<Map<String, Object>>) controller
                .audit(100, "SUCCESS", "needle", 2, 6).data();
        assertThat(filtered.total()).isEqualTo(10);
        assertThat(filtered.totalPages()).isEqualTo(2);
        assertThat(filtered.items()).hasSize(4)
                .allSatisfy(row -> assertThat(row.get("question").toString()).contains("needle"));

        Object legacy = controller.audit(7, "", "", null, null).data();
        assertThat(legacy).isInstanceOf(List.class);
        assertThat((List<Map<String, Object>>) legacy).hasSize(7);
    }
}
