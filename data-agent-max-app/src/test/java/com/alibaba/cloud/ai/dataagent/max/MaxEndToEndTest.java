/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max;

import java.math.BigDecimal;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = { "max.query.cache-seconds=60",
        "spring.datasource.url=jdbc:h2:mem:max-e2e;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MaxEndToEndTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private QueryExecutionService queryExecution;

    @Test
    void publicHealthAndPrivateApisHaveCorrectBoundary() throws Exception {
        mvc.perform(get("/api/system/health")).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("UP"));
        mvc.perform(get("/api/dashboard/summary")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mvc.perform(get("/ui-test/session")).andExpect(status().isNotFound());
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl("index.html"));
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Data Agent Max")));
    }

    @Test
    void adminCanReadRealDashboardWithoutSecrets() throws Exception {
        Login admin = login("admin", "Admin@123");
        mvc.perform(get("/api/dashboard/summary").header("Authorization", admin.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders").value(600)).andExpect(jsonPath("$.data.trendRows").isArray())
                .andExpect(jsonPath("$.data.regionRows").isArray());
        mvc.perform(get("/api/models").header("Authorization", admin.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.provider=='deepseek')]").exists())
                .andExpect(jsonPath("$.data[*].apiKey").doesNotExist())
                .andExpect(jsonPath("$.data[*].apiKeySecret").doesNotExist());
        mvc.perform(get("/api/system/demo-stats").header("Authorization", admin.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.knowledge_document").value(org.hamcrest.Matchers.greaterThanOrEqualTo(288)))
                .andExpect(jsonPath("$.data.sales_order").value(600));
    }

    @Test
    void naturalLanguageQueryPersistsTraceAndMessages() throws Exception {
        Login analyst = login("analyst", "Analyst@123");
        MvcResult result = mvc.perform(post("/api/chat/ask").header("Authorization", analyst.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"按月分析销售额和订单量\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rowCount").isNumber())
                .andExpect(jsonPath("$.data.sql").isString()).andExpect(jsonPath("$.data.steps").isArray()).andReturn();
        JsonNode answer = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        assertThat(answer.path("rows").size()).isGreaterThan(0);
        mvc.perform(get("/api/chat/sessions/{id}/messages", answer.path("sessionId").asText())
                .header("Authorization", analyst.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get("/api/audit/{trace}", answer.path("traceId").asText()).header("Authorization", analyst.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("SUCCESS"));
        mvc.perform(get("/api/export/query/{trace}.csv", answer.path("traceId").asText())
                .header("Authorization", analyst.bearer())).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/csv")));
    }

    @Test
    void regionalViewerCannotSeeGlobalTotalsOrOtherSessions() throws Exception {
        Login admin = login("admin", "Admin@123");
        Login viewer = login("viewer", "Viewer@123");
        MvcResult response = mvc.perform(post("/api/chat/ask").header("Authorization", viewer.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"销售总额\"}")).andExpect(status().isOk())
                .andReturn();
        BigDecimal actual = objectMapper.readTree(response.getResponse().getContentAsString()).path("data").path("rows")
                .get(0).get(0).decimalValue();
        BigDecimal expected = jdbc.queryForObject("SELECT SUM(net_amount) FROM sales_order WHERE region IN ('华东','华南')",
                BigDecimal.class);
        assertThat(actual).isEqualByComparingTo(expected);
        String adminSession = jdbc.queryForObject("SELECT id FROM chat_session WHERE user_id=1 LIMIT 1", String.class);
        mvc.perform(get("/api/chat/sessions/{id}/messages", adminSession).header("Authorization", viewer.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/users").header("Authorization", viewer.bearer())).andExpect(status().isForbidden());
        mvc.perform(post("/api/sql/execute").header("Authorization", viewer.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sql\":\"SELECT * FROM sales_order\"}")).andExpect(status().isForbidden());
    }

    @Test
    void sqlWorkspaceBlocksAttacksAndRunsSafeQueries() throws Exception {
        Login analyst = login("analyst", "Analyst@123");
        mvc.perform(post("/api/sql/execute").header("Authorization", analyst.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sql\":\"SELECT * FROM sales_order; DROP TABLE sales_order\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("SQL_POLICY_VIOLATION"));
        mvc.perform(post("/api/sql/execute").header("Authorization", analyst.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sql\":\"SELECT * FROM app_user\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/sql/execute").header("Authorization", analyst.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sql\":\"SELECT category,COUNT(*) AS products FROM product GROUP BY category\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rowCount").isNumber());
        mvc.perform(post("/api/sql/snippets").header("Authorization", analyst.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"集成测试片段\",\"sql\":\"SELECT * FROM product\",\"shared\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("集成测试片段"));
    }

    @Test
    void cookieWritesNeedCsrfButBearerDoesNot() throws Exception {
        Login admin = login("admin", "Admin@123");
        String body = "{\"name\":\"CSRF测试看板\",\"layoutJson\":\"{\\\"widgets\\\":[]}\",\"shared\":false}";
        mvc.perform(post("/api/dashboards").cookie(admin.cookie()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("CSRF_TOKEN_INVALID"));
        mvc.perform(post("/api/dashboards").cookie(admin.cookie()).header("X-CSRF-Token", admin.csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
    }

    @Test
    void reportsAlertsMetricsAndLocalModelRunEndToEnd() throws Exception {
        Login admin = login("admin", "Admin@123");
        MvcResult report = mvc.perform(post("/api/reports").header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"<script>alert(1)</script>经营报告\",\"format\":\"HTML\","
                        + "\"question\":\"各区域销售对比\"}")).andExpect(status().isOk()).andReturn();
        long reportId = objectMapper.readTree(report.getResponse().getContentAsString()).path("data").path("id").asLong();
        mvc.perform(get("/api/reports/{id}/download", reportId).header("Authorization", admin.bearer()))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers
                        .containsString("<script>"))));
        mvc.perform(post("/api/metrics").header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"integration_revenue\",\"name\":\"集成测试净收入\",\"expression\":\"SUM(net_amount)\","
                        + "\"dimensions\":\"region\",\"unit\":\"CNY\",\"owner\":\"QA\",\"enabled\":true}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/knowledge").header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"集成测试知识\",\"category\":\"QA\",\"content\":\"净收入口径测试\",\"tags\":\"test\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/knowledge").param("q", "净收入口径").header("Authorization", admin.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].title").value("集成测试知识"));
        mvc.perform(post("/api/models/1/test").header("Authorization", admin.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));
        mvc.perform(post("/api/alerts/evaluate").header("Authorization", admin.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.evaluated").isNumber());
    }

    @Test
    void adminCanCreateAndDeleteUserButNotSelf() throws Exception {
        Login admin = login("admin", "Admin@123");
        MvcResult created = mvc.perform(post("/api/users").header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"integration_user\",\"displayName\":\"集成用户\","
                        + "\"password\":\"SafePass@123\",\"role\":\"VIEWER\",\"regionScope\":\"华东\",\"enabled\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.password").doesNotExist()).andReturn();
        long id = objectMapper.readTree(created.getResponse().getContentAsString()).path("data").path("id").asLong();
        mvc.perform(delete("/api/users/{id}", id).header("Authorization", admin.bearer())).andExpect(status().isOk());
        Boolean enabled = jdbc.queryForObject("SELECT enabled FROM app_user WHERE id=?", Boolean.class, id);
        assertThat(enabled).isFalse();
        mvc.perform(delete("/api/users/1").header("Authorization", admin.bearer())).andExpect(status().isBadRequest());
    }

    @Test
    void cacheHitsHavePersistentFreshTracesAndFailuresAreAudited() {
        CurrentUser analyst = new CurrentUser(2L, "analyst", "分析师", "ANALYST", "*");
        String sql = "SELECT COUNT(*) AS products FROM product";
        var first = queryExecution.execute(sql, analyst, "cache-regression", "TEST");
        var second = queryExecution.execute(sql, analyst, "cache-regression", "TEST");
        assertThat(second.cached()).isTrue();
        assertThat(second.traceId()).isNotEqualTo(first.traceId());
        Integer traces = jdbc.queryForObject("SELECT COUNT(*) FROM query_audit WHERE trace_id IN (?,?)", Integer.class,
                first.traceId(), second.traceId());
        assertThat(traces).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> queryExecution.execute("DELETE FROM product", analyst,
                "failure-persistence-test", "TEST"));
        Integer failures = jdbc.queryForObject("SELECT COUNT(*) FROM query_audit WHERE question='failure-persistence-test' "
                + "AND status='FAILED'", Integer.class);
        assertThat(failures).isEqualTo(1);
    }

    @Test
    void dailyMetricsAndSeededTemplatesRespectPolicy() {
        CurrentUser viewer = new CurrentUser(3L, "viewer", "观察员", "VIEWER", "华东,华南");
        var metrics = queryExecution.execute("SELECT dimension FROM daily_metric ORDER BY id DESC", viewer,
                "daily-rls-test", "TEST");
        assertThat(metrics.rows()).isNotEmpty().allSatisfy(row -> {
            String dimension = row.get(0).toString();
            assertThat(!dimension.startsWith("region=") || dimension.equals("region=华东")
                    || dimension.equals("region=华南")).isTrue();
        });
        CurrentUser admin = new CurrentUser(1L, "admin", "管理员", "ADMIN", "*");
        var templates = jdbc.queryForList("SELECT DISTINCT sql_text FROM saved_query", String.class);
        assertThat(templates).isNotEmpty().allSatisfy(sql -> assertThat(queryExecution.execute(sql, admin,
                "seed-template-test", "TEST").rowCount()).isGreaterThan(0));
    }

    @Test
    void previewRoleAndDatasourceInitPoliciesAreEnforced() throws Exception {
        Login admin = login("admin", "Admin@123");
        Login viewer = login("viewer", "Viewer@123");
        mvc.perform(post("/api/chat/ask").header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"销售总额\",\"execute\":false}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requiresReview").value(true)).andExpect(jsonPath("$.data.rows").isEmpty());
        mvc.perform(post("/api/dashboards").header("Authorization", viewer.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"越权看板\",\"layoutJson\":\"{}\",\"shared\":false}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/reports").header("Authorization", viewer.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"越权报告\",\"format\":\"HTML\",\"question\":\"销售总额\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/datasources").header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"恶意数据源\",\"dbType\":\"H2\",\"jdbcUrl\":"
                        + "\"jdbc:h2:mem:attack;INIT=RUNSCRIPT FROM 'http://127.0.0.1/x.sql'\",\"username\":\"sa\"}"))
                .andExpect(status().isBadRequest());
    }

    private Login login(String username, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andExpect(header().string("Set-Cookie",
                        org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("HttpOnly"),
                                org.hamcrest.Matchers.containsString("SameSite=Strict"))))
                .andReturn();
        Cookie cookie = result.getResponse().getCookie("max_session");
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        return new Login(cookie.getValue(), data.path("csrfToken").asText(), cookie);
    }

    private record Login(String token, String csrf, Cookie cookie) {
        String bearer() {
            return "Bearer " + token;
        }
    }
}
