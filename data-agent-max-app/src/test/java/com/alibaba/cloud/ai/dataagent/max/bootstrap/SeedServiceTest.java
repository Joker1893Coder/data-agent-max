/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextBeforeModesTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("test")
@SpringBootTest(properties = { "max.data.seed-enabled=true", "max.data.seed-orders=300",
        "spring.datasource.url=jdbc:h2:mem:seed-service-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@TestExecutionListeners(inheritListeners = false, listeners = { DirtiesContextBeforeModesTestExecutionListener.class,
        DependencyInjectionTestExecutionListener.class, DirtiesContextTestExecutionListener.class })
class SeedServiceTest {

    @Autowired
    private SeedService seedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void seedsRequiredBusinessAndMetadataVolumes() {
        Map<String, Long> counts = this.seedService.tableCounts();

        assertThat(counts.get("customer")).isGreaterThanOrEqualTo(3000);
        assertThat(counts.get("product")).isGreaterThanOrEqualTo(600);
        assertThat(counts.get("sales_order")).isEqualTo(300);
        assertThat(counts.get("order_item")).isGreaterThanOrEqualTo(600);
        assertThat(counts.get("marketing_campaign")).isGreaterThanOrEqualTo(180);
        assertThat(counts.get("daily_metric")).isGreaterThanOrEqualTo(1500);

        assertThat(counts.get("app_user")).isGreaterThanOrEqualTo(30);
        assertThat(counts.get("semantic_metric")).isGreaterThanOrEqualTo(60);
        assertThat(counts.get("knowledge_document")).isGreaterThanOrEqualTo(240);
        assertThat(counts.get("query_example")).isGreaterThanOrEqualTo(80);
        assertThat(counts.get("chat_session")).isGreaterThanOrEqualTo(60);
        assertThat(counts.get("chat_message")).isGreaterThanOrEqualTo(300);
        assertThat(counts.get("query_audit")).isGreaterThanOrEqualTo(600);
        assertThat(counts.get("saved_query")).isGreaterThanOrEqualTo(80);
        assertThat(counts.get("dashboard_config")).isGreaterThanOrEqualTo(50);
        assertThat(counts.get("report_config")).isGreaterThanOrEqualTo(120);
        assertThat(counts.get("alert_rule")).isGreaterThanOrEqualTo(60);
        assertThat(counts.get("alert_event")).isGreaterThanOrEqualTo(180);
        assertThat(counts.get("model_config")).isEqualTo(6);
        assertThat(counts.get("datasource_config")).isEqualTo(2);
    }

    @Test
    void orderHeadersExactlyMatchTheirItems() {
        Long mismatches = this.jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM sales_order o
                WHERE o.gross_amount <> (SELECT SUM(oi.quantity * oi.unit_price) FROM order_item oi
                    WHERE oi.order_id = o.id)
                   OR o.discount_amount <> (SELECT SUM(oi.discount) FROM order_item oi WHERE oi.order_id = o.id)
                   OR o.net_amount <> (SELECT SUM(oi.net_amount) FROM order_item oi WHERE oi.order_id = o.id)
                   OR o.net_amount <> o.gross_amount - o.discount_amount
                   OR o.quantity <> (SELECT SUM(oi.quantity) FROM order_item oi WHERE oi.order_id = o.id)
                """, Long.class);

        assertThat(mismatches).isZero();
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sales_order o WHERE (SELECT COUNT(*) FROM order_item i WHERE i.order_id=o.id) < 2",
                Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sales_order WHERE gross_amount < 0 OR discount_amount < 0 OR net_amount < 0",
                Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject("SELECT MIN(net_amount) FROM sales_order", BigDecimal.class))
                .isPositive();
    }

    @Test
    void allForeignKeysResolveAndDatesUseTwoCompleteYears() {
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sales_order o LEFT JOIN customer c ON c.id=o.customer_id WHERE c.id IS NULL",
                Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM order_item i
                LEFT JOIN sales_order o ON o.id=i.order_id LEFT JOIN product p ON p.id=i.product_id
                WHERE o.id IS NULL OR p.id IS NULL
                """, Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM chat_message m LEFT JOIN chat_session s ON s.id=m.session_id WHERE s.id IS NULL
                """, Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alert_event e LEFT JOIN alert_rule r ON r.id=e.rule_id WHERE r.id IS NULL",
                Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM alert_rule r
                WHERE NOT EXISTS (SELECT 1 FROM daily_metric d WHERE d.metric_code=r.metric_code)
                """, Long.class)).isZero();

        LocalDate first = LocalDate.of(LocalDate.now().getYear() - 2, 1, 1);
        LocalDate last = LocalDate.of(LocalDate.now().getYear() - 1, 12, 31);
        LocalDate minimum = this.jdbcTemplate.queryForObject("SELECT MIN(order_date) FROM sales_order", java.sql.Date.class)
                .toLocalDate();
        LocalDate maximum = this.jdbcTemplate.queryForObject("SELECT MAX(order_date) FROM sales_order", java.sql.Date.class)
                .toLocalDate();
        assertThat(minimum).isBetween(first, last);
        assertThat(maximum).isBetween(first, last);
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT YEAR(order_date)) FROM sales_order", Integer.class)).isEqualTo(2);
        assertThat(this.jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT region) FROM sales_order", Integer.class))
                .isEqualTo(6);
        assertThat(this.jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT channel) FROM sales_order", Integer.class))
                .isEqualTo(5);
    }

    @Test
    void restartDoesNotInsertOrResetPasswords() throws Exception {
        Map<String, Long> before = this.seedService.tableCounts();
        String oldHash = this.jdbcTemplate.queryForObject("SELECT password_hash FROM app_user WHERE username='admin'",
                String.class);

        this.seedService.run(new DefaultApplicationArguments());

        assertThat(this.seedService.tableCounts()).isEqualTo(before);
        assertThat(this.jdbcTemplate.queryForObject("SELECT password_hash FROM app_user WHERE username='admin'",
                String.class)).isEqualTo(oldHash);
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        assertThat(encoder.matches("Admin@123", oldHash)).isTrue();
        assertThat(encoder.matches("Analyst@123", this.jdbcTemplate.queryForObject(
                "SELECT password_hash FROM app_user WHERE username='analyst'", String.class))).isTrue();
        assertThat(encoder.matches("Viewer@123", this.jdbcTemplate.queryForObject(
                "SELECT password_hash FROM app_user WHERE username='viewer'", String.class))).isTrue();
    }

    @Test
    void onlyLocalModelIsEnabledWithoutSecrets() {
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM model_config WHERE provider='local' AND enabled=TRUE AND is_default=TRUE",
                Long.class)).isEqualTo(1);
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM model_config WHERE provider<>'local' AND (enabled=TRUE OR api_key_secret IS NOT NULL)",
                Long.class)).isZero();
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM datasource_config WHERE db_type='H2' AND enabled=TRUE", Long.class)).isEqualTo(1);
    }

}
