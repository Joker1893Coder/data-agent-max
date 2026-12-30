/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.AutomationDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = { "max.data.seed-enabled=false", "max.automation.demo-seed-enabled=false",
        "max.hive.demo-seed-enabled=false", "max.cluster.demo-seed-enabled=false",
        "max.security.demo-role-users-enabled=false", "max.automation.initial-delay-ms=3600000",
        "max.automation.notification-connect-timeout-seconds=2", "max.automation.notification-request-timeout-seconds=2",
        "spring.datasource.url=jdbc:h2:mem:automation-notification-test;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@ActiveProfiles("test")
class NotificationServiceIntegrationTest {

    private static final long OWNER = 911;

    private static final long OTHER = 912;

    private static final long ADMIN = 913;

    private static final String SECRET = "test-only-notification-secret";

    @Autowired
    private NotificationService notifications;

    @Autowired
    private SkillService skills;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    private HttpServer server;

    private final AtomicInteger requests = new AtomicInteger();

    private final AtomicInteger responseCode = new AtomicInteger(200);

    private final AtomicReference<String> authorization = new AtomicReference<>();

    private final AtomicReference<String> lastBody = new AtomicReference<>();

    private String endpoint;

    @BeforeEach
    void setUp() throws IOException {
        AuthContext.clear();
        jdbc.update("DELETE FROM notification_delivery");
        jdbc.update("DELETE FROM skill_run");
        jdbc.update("DELETE FROM skill_approval");
        jdbc.update("DELETE FROM skill");
        jdbc.update("DELETE FROM notification_channel");
        user(OWNER, "notification_owner", "ANALYST");
        user(OTHER, "notification_other", "ANALYST");
        user(ADMIN, "admin", "ADMIN");
        setUser(OWNER, "ANALYST");
        requests.set(0);
        responseCode.set(200);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/hook", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(responseCode.get(), -1);
            exchange.close();
        });
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook?access_token=url-token-must-hide";
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        AuthContext.clear();
    }

    @Test
    void allChannelsUseRealLoopbackHttpAndDryRunNeverSends() throws Exception {
        int expectedRequests = 0;
        for (String type : List.of("DINGTALK", "FEISHU", "WECOM", "EMAIL_GATEWAY")) {
            String inputType = "EMAIL_GATEWAY".equals(type) ? "EMAIL" : type;
            NotificationService.NotificationChannelView channel = notifications.create(
                    new NotificationService.NotificationInput(type + " loopback", inputType, endpoint, SECRET, true));
            assertThat(channel.channelType()).isEqualTo(type);
            assertThat(channel.secretConfigured()).isTrue();
            assertThat(channel.endpointConfigured()).isTrue();
            assertThat(channel.endpointUrl()).doesNotContain("url-token-must-hide", "access_token");
            String stored = jdbc.queryForObject("SELECT secret_secret FROM notification_channel WHERE id=?", String.class,
                    channel.id());
            assertThat(stored).startsWith("v1:").doesNotContain(SECRET);
            assertThat(objectMapper.writeValueAsString(channel)).doesNotContain(SECRET, "url-token-must-hide");

            NotificationService.DeliveryView dryRun = notifications.test(channel.id(), true, "dry run only");
            assertThat(dryRun.status()).isEqualTo("DRY_RUN");
            assertThat(dryRun.delivered()).isFalse();
            assertThat(requests.get()).isEqualTo(expectedRequests);

            NotificationService.DeliveryView delivered = notifications.test(channel.id(), false, "loopback proof");
            expectedRequests++;
            assertThat(delivered.status()).isEqualTo("SUCCEEDED");
            assertThat(delivered.responseCode()).isEqualTo(200);
            assertThat(delivered.delivered()).isTrue();
            assertThat(requests.get()).isEqualTo(expectedRequests);
            assertThat(authorization.get()).isEqualTo("Bearer " + SECRET);
            assertThat(lastBody.get()).contains("loopback proof");
            if ("FEISHU".equals(type)) {
                assertThat(lastBody.get()).contains("msg_type");
            }
            else if ("EMAIL_GATEWAY".equals(type)) {
                assertThat(lastBody.get()).contains("subject").doesNotContain("smtp");
            }
            else {
                assertThat(lastBody.get()).contains("msgtype");
            }
        }
    }

    @Test
    void successfulRunDeliversAndNotificationFailureNeverMasksQuerySuccess() {
        NotificationService.NotificationChannelView channel = notifications.create(
                new NotificationService.NotificationInput("automatic", "DINGTALK", endpoint, SECRET, true));
        SkillService.SkillView skill = skills.create(new SkillService.SkillInput("AUTO_NOTIFY", "自动通知", "ANALYSIS",
                Map.of("question", "销售概览", "notificationChannelIds", List.of(channel.id())), "GLOBAL", 3600, false));

        SkillService.SkillRunView first = skills.run(skill.id());
        assertThat(first.status()).isEqualTo("SUCCEEDED");
        assertThat(requests.get()).isEqualTo(1);
        NotificationService.DeliveryView delivered = deliveryForRun(first.id());
        assertThat(delivered.status()).isEqualTo("SUCCEEDED");
        assertThat(delivered.skillRunId()).isEqualTo(first.id());

        responseCode.set(500);
        SkillService.SkillRunView second = skills.run(skill.id());
        assertThat(second.status()).isEqualTo("SUCCEEDED");
        assertThat(deliveryForRun(second.id()).status()).isEqualTo("FAILED");
        assertThat(requests.get()).isEqualTo(2);

        NotificationService.NotificationChannelView missing = notifications.create(
                new NotificationService.NotificationInput("automatic-missing", "EMAIL", null, null, true));
        assertThat(missing.channelType()).isEqualTo("EMAIL_GATEWAY");
        skills.update(skill.id(), new SkillService.SkillInput("AUTO_NOTIFY", "自动通知", "ANALYSIS",
                Map.of("question", "销售概览", "notificationChannelIds", List.of(missing.id())), "GLOBAL", 3600,
                false));
        SkillService.SkillRunView third = skills.run(skill.id());
        assertThat(third.status()).isEqualTo("SUCCEEDED");
        assertThat(deliveryForRun(third.id()).status()).isEqualTo("CONFIG_REQUIRED");
        assertThat(requests.get()).isEqualTo(2);
    }

    private NotificationService.DeliveryView deliveryForRun(long runId) {
        return jdbc.queryForObject("SELECT id,channel_id,skill_run_id,status,response_code,message,dry_run,created_at "
                + "FROM notification_delivery WHERE skill_run_id=?", (rs, rowNum) -> new NotificationService.DeliveryView(
                        rs.getLong("id"), rs.getLong("channel_id"), rs.getLong("skill_run_id"), rs.getString("status"),
                        rs.getInt("response_code"), rs.getString("message"), rs.getBoolean("dry_run"),
                        "SUCCEEDED".equals(rs.getString("status")), rs.getTimestamp("created_at").toLocalDateTime()),
                runId);
    }

    @Test
    void missingConfigAndFailureAreSafeAndOwnershipIsEnforced() {
        NotificationService.NotificationChannelView missing = notifications.create(
                new NotificationService.NotificationInput("unconfigured", "DINGTALK", null, null, true));
        NotificationService.DeliveryView config = notifications.test(missing.id(), false, "must not send");
        assertThat(config.status()).isEqualTo("CONFIG_REQUIRED");
        assertThat(config.delivered()).isFalse();
        assertThat(requests.get()).isZero();

        NotificationService.NotificationChannelView configured = notifications.create(
                new NotificationService.NotificationInput("failure", "DINGTALK", endpoint, SECRET, true));
        responseCode.set(500);
        NotificationService.DeliveryView failed = notifications.test(configured.id(), false, "failure proof");
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.responseCode()).isEqualTo(500);
        assertThat(failed.delivered()).isFalse();
        assertThat(failed.message()).doesNotContain(SECRET, "url-token-must-hide");
        assertThat(requests.get()).isEqualTo(1);

        assertThatThrownBy(() -> notifications.create(new NotificationService.NotificationInput("unsafe", "DINGTALK",
                "http://example.com/hook", SECRET, true))).isInstanceOf(ApiException.class).hasMessageContaining("loopback");
        assertThat(requests.get()).isEqualTo(1);

        setUser(OTHER, "ANALYST");
        assertThat(notifications.list(1, 20).total()).isZero();
        assertThatThrownBy(() -> notifications.test(configured.id(), false, "ownership"))
                .isInstanceOf(ApiException.class).hasMessageContaining("其他用户");
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test
    void demoSeedIsInertIdempotentAndPreservesHumanEdits() {
        AutomationDemoSeedService seed = new AutomationDemoSeedService(jdbc, objectMapper);
        seed.run(new DefaultApplicationArguments());
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM skill WHERE code LIKE 'DEMO_%'", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_channel WHERE name LIKE 'DEMO%'", Long.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM skill WHERE code LIKE 'DEMO_%' "
                + "AND enabled=FALSE AND published=FALSE AND next_run_at IS NULL", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_channel WHERE name LIKE 'DEMO%' "
                + "AND endpoint_url IS NULL AND secret_secret IS NULL", Long.class)).isEqualTo(2);

        jdbc.update("UPDATE skill SET name='人工修改保留' WHERE code='DEMO_SALES_OVERVIEW'");
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForObject("SELECT name FROM skill WHERE code='DEMO_SALES_OVERVIEW'", String.class))
                .isEqualTo("人工修改保留");
        assertThat(requests.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery", Long.class)).isZero();
    }

    private void user(long id, String username, String role) {
        jdbc.update("DELETE FROM app_user WHERE id=?", id);
        jdbc.update("INSERT INTO app_user(id,username,display_name,password_hash,role,region_scope,enabled) "
                + "VALUES(?,?,?,?,?,'*',TRUE)", id, username, username, "not-used", role);
    }

    private static void setUser(long id, String role) {
        AuthContext.clear();
        AuthContext.set(new AuthenticatedSession(new CurrentUser(id, "user" + id, "User " + id, role, "*"), "test",
                Instant.now().plusSeconds(300)));
    }

}
