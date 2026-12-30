/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.YearMonth;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class ForecastServiceTest {

    private static final String TASK_ONE = "11111111-1111-1111-1111-111111111111";

    private static final String TASK_TWO = "22222222-2222-2222-2222-222222222222";

    private static final String TASK_RUNNING = "33333333-3333-3333-3333-333333333333";

    private JdbcTemplate jdbc;

    private ForecastService service;

    private ForecastController controller;

    private long orderId;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE agent_task(id VARCHAR(36) PRIMARY KEY,user_id BIGINT NOT NULL,"
                + "domain_code VARCHAR(80) NOT NULL,status VARCHAR(30) NOT NULL)");
        jdbc.execute("CREATE TABLE sales_order(id BIGINT PRIMARY KEY,order_date DATE NOT NULL,"
                + "region VARCHAR(30) NOT NULL,net_amount DECIMAL(18,2) NOT NULL)");
        jdbc.execute("CREATE TABLE query_audit(trace_id VARCHAR(36),user_id BIGINT,question CLOB,sql_text CLOB,"
                + "status VARCHAR(30),row_count INT,duration_ms BIGINT,model_provider VARCHAR(80),"
                + "error_message VARCHAR(1000),created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        insertTask(TASK_ONE, 1, "GLOBAL", "SUCCEEDED");
        insertTask(TASK_TWO, 2, "SOUTH", "SUCCEEDED");
        insertTask(TASK_RUNNING, 1, "GLOBAL", "RUNNING");
        QueryExecutionService queries = new QueryExecutionService(jdbc, new QueryGuard(), 0, 1000, 8);
        service = new ForecastService(jdbc, queries);
        controller = new ForecastController(service);
        login(1, "ANALYST", "华东");
    }

    @AfterEach
    void clearAuthentication() {
        AuthContext.clear();
    }

    @Test
    void returnsActualPointsAndBoundedFiniteRegressionWithRlsTrace() {
        insertOrders("华东", 12, 100, 10);
        insertOrders("华南", 12, 100_000, 0);

        ForecastService.ForecastResponse response = service.forecast(TASK_ONE, 3);

        assertThat(response.taskId()).isEqualTo(TASK_ONE);
        assertThat(response.months()).isEqualTo(3);
        assertThat(response.domainCode()).isEqualTo("GLOBAL");
        assertThat(response.method()).isEqualTo("STATISTICAL_FORECAST");
        assertThat(response.traceId()).isNotBlank();
        assertThat(response.actualPoints()).hasSize(12);
        assertThat(response.actualPoints().get(0).month()).isEqualTo("2025-01");
        assertThat(response.actualPoints().get(0).value()).isEqualTo(100);
        assertThat(response.actualPoints().get(11).month()).isEqualTo("2025-12");
        assertThat(response.actualPoints().get(11).value()).isEqualTo(210);
        assertThat(response.actualPoints()).noneMatch(point -> point.value() >= 100_000);
        assertThat(response.forecastPoints()).hasSize(3);
        assertThat(response.forecastPoints()).extracting(ForecastService.ForecastPoint::month)
                .containsExactly("2026-01", "2026-02", "2026-03");
        assertThat(response.forecastPoints()).allMatch(point -> Double.isFinite(point.value()));
        assertThat(response.forecastPoints().get(0).value()).isCloseTo(220, within(0.000001));
        assertThat(response.forecastPoints().get(2).value()).isCloseTo(240, within(0.000001));
        assertThat(response.assumptions()).isNotEmpty().anyMatch(item -> item.contains("不代表业务因果"));
        assertThat(jdbc.queryForObject("SELECT user_id FROM query_audit WHERE trace_id=?", Long.class,
                response.traceId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT model_provider FROM query_audit WHERE trace_id=?", String.class,
                response.traceId())).isEqualTo("STATISTICAL_FORECAST");
    }

    @Test
    void secondUserGetsOnlyTheirOwnTaskAndRegionalRows() {
        insertOrders("华东", 12, 100, 10);
        insertOrders("华南", 12, 500, 0);
        login(2, "ANALYST", "华南");

        ForecastService.ForecastResponse south = controller.forecast(
                new ForecastController.ForecastRequest(TASK_TWO, 2, "SOUTH")).data();
        assertThat(south.taskId()).isEqualTo(TASK_TWO);
        assertThat(south.actualPoints()).hasSize(12).allMatch(point -> point.value() == 500);
        assertThat(south.forecastPoints()).hasSize(2).allMatch(point -> point.value() == 500);
        assertThatThrownBy(() -> service.forecast(TASK_ONE, 1)).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex.status()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void fewerThanSixNonZeroActualPointsIsExplicitBadRequest() {
        insertOrders("华东", 5, 100, 10);
        insertOrder("华东", YearMonth.of(2025, 6), 0);

        assertThatThrownBy(() -> service.forecast(TASK_ONE, 2)).isInstanceOfSatisfying(ApiException.class, ex -> {
            assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ex).hasMessageContaining("至少需要 6 个非零实际点").hasMessageContaining("当前只有 5 个");
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM query_audit", Long.class)).isEqualTo(1);
    }

    @Test
    void taskStatusMonthsAndDomainAreValidatedBeforeForecasting() {
        insertOrders("华东", 6, 100, 10);
        assertThatThrownBy(() -> service.forecast(TASK_RUNNING, 1)).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex).hasMessageContaining("仅已成功完成"));
        assertThatThrownBy(() -> service.forecast(TASK_ONE, 0)).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex).hasMessageContaining("1 到 6"));
        assertThatThrownBy(() -> service.forecast(TASK_ONE, 7)).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex).hasMessageContaining("1 到 6"));
        assertThatThrownBy(() -> service.forecast(TASK_ONE, 1, "OTHER", currentUser()))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex).hasMessageContaining("domainCode"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM query_audit", Long.class)).isZero();
    }

    private void insertTask(String id, long userId, String domain, String status) {
        jdbc.update("INSERT INTO agent_task(id,user_id,domain_code,status) VALUES(?,?,?,?)", id, userId, domain,
                status);
    }

    private void insertOrders(String region, int count, double initial, double monthlyIncrease) {
        for (int index = 0; index < count; index++) {
            insertOrder(region, YearMonth.of(2025, 1).plusMonths(index), initial + monthlyIncrease * index);
        }
    }

    private void insertOrder(String region, YearMonth month, double value) {
        jdbc.update("INSERT INTO sales_order(id,order_date,region,net_amount) VALUES(?,?,?,?)", ++orderId,
                Date.valueOf(month.atDay(15)), region, BigDecimal.valueOf(value));
    }

    private void login(long id, String role, String region) {
        AuthContext.set(new AuthenticatedSession(new CurrentUser(id, "user" + id, "User " + id, role, region),
                "csrf", null));
    }

    private CurrentUser currentUser() {
        return AuthContext.current();
    }
}
