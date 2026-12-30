/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = { "max.data.seed-enabled=false", "max.automation.demo-seed-enabled=false",
        "max.hive.demo-seed-enabled=false", "max.cluster.demo-seed-enabled=false",
        "max.security.demo-role-users-enabled=false", "max.automation.initial-delay-ms=3600000",
        "spring.datasource.url=jdbc:h2:mem:automation-skill-test;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@ActiveProfiles("test")
class SkillServiceIntegrationTest {

    private static final long ADMIN = 901;

    private static final long OWNER = 902;

    private static final long OTHER = 903;

    @Autowired
    private SkillService skills;

    @Autowired
    private ScheduledWorker worker;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private QueryExecutionService queries;

    @BeforeEach
    void setUp() {
        AuthContext.clear();
        jdbc.update("DELETE FROM notification_delivery");
        jdbc.update("DELETE FROM skill_run");
        jdbc.update("DELETE FROM skill_approval");
        jdbc.update("DELETE FROM skill");
        user(ADMIN, "automation_admin", "ADMIN");
        user(OWNER, "automation_owner", "ANALYST");
        user(OTHER, "automation_other", "ANALYST");
        successfulQuery();
    }

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    @Test
    void crudOwnershipApprovalAndEditBackToDraft() {
        setUser(OWNER, "ANALYST");
        SkillService.SkillView created = skills.create(input("owner_skill", "销售概览", false));
        assertThat(created.publicationStatus()).isEqualTo("DRAFT");
        assertThat(created.definition()).containsEntry("question", "销售概览");

        SkillService.SkillView updated = skills.update(created.id(), input("owner_skill", "销售概览更新", true));
        assertThat(updated.enabled()).isTrue();
        assertThat(updated.published()).isFalse();
        assertThat(updated.nextRunAt()).isNull();

        SkillService.ApprovalView pending = skills.publish(created.id());
        assertThat(pending.status()).isEqualTo("PENDING");
        assertThat(pending.requestedBy()).isEqualTo(OWNER);
        assertThat(skills.publish(created.id()).id()).isEqualTo(pending.id());
        assertThatThrownBy(() -> skills.approve(pending.id(), "self")).isInstanceOf(ApiException.class)
                .hasMessageContaining("ADMIN");

        setUser(OTHER, "ANALYST");
        assertThat(skills.list(1, 20).total()).isZero();
        assertThatThrownBy(() -> skills.update(created.id(), input("owner_skill", "越权", false)))
                .isInstanceOf(ApiException.class).hasMessageContaining("其他用户");
        assertThatThrownBy(() -> skills.delete(created.id())).isInstanceOf(ApiException.class);

        setUser(ADMIN, "ADMIN");
        SkillService.ApprovalView approved = skills.approve(pending.id(), "允许只读发布");
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.approverId()).isEqualTo(ADMIN);
        SkillService.SkillView published = skills.list(1, 20).items().get(0);
        assertThat(published.published()).isTrue();
        assertThat(published.nextRunAt()).isNotNull();

        setUser(OWNER, "ANALYST");
        Map<String, Object> changedDefinition = Map.of("question", "各渠道销售额占比");
        SkillService.SkillView edited = skills.update(created.id(), new SkillService.SkillInput("owner_skill",
                "销售概览更新", "ANALYSIS", changedDefinition, "GLOBAL", 3600, true));
        assertThat(edited.published()).isFalse();
        assertThat(edited.publicationStatus()).isEqualTo("DRAFT");
        assertThat(edited.nextRunAt()).isNull();
        SkillService.ApprovalView second = skills.publish(created.id());
        assertThat(second.id()).isNotEqualTo(pending.id());
        setUser(ADMIN, "ADMIN");
        assertThat(skills.reject(second.id(), "需补充口径").status()).isEqualTo("REJECTED");
        assertThat(skills.approvals(1, 1).total()).isEqualTo(2);

        SkillService.SkillView adminSkill;
        setUser(ADMIN, "ADMIN");
        adminSkill = skills.create(input("admin_self", "管理员技能", false));
        SkillService.ApprovalView self = skills.publish(adminSkill.id());
        assertThatThrownBy(() -> skills.approve(self.id(), "self elevate")).isInstanceOf(ApiException.class)
                .hasMessageContaining("自己");
    }

    @Test
    void schedulerUsesOwnerAndAtomicallyClaimsOnlyOnce() {
        setUser(OWNER, "ANALYST");
        SkillService.SkillView skill = skills.create(input("scheduled_skill", "定时销售", true));
        SkillService.ApprovalView approval = skills.publish(skill.id());
        setUser(ADMIN, "ADMIN");
        skills.approve(approval.id(), "ok");
        jdbc.update("UPDATE skill SET next_run_at=? WHERE id=?", java.sql.Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)),
                skill.id());
        AtomicReference<CurrentUser> executionUser = new AtomicReference<>();
        when(queries.execute(anyString(), any(), anyString(), anyString(), anyInt())).thenAnswer(invocation -> {
            executionUser.set(invocation.getArgument(1));
            return result();
        });

        assertThat(worker.pollNow()).isEqualTo(1);
        assertThat(worker.pollNow()).isZero();
        assertThat(executionUser.get().id()).isEqualTo(OWNER);
        assertThat(AuthContext.current().id()).isEqualTo(ADMIN);

        setUser(OWNER, "ANALYST");
        PageResponse<SkillService.SkillRunView> runs = skills.runs(skill.id(), 1, 20);
        assertThat(runs.total()).isEqualTo(1);
        SkillService.SkillRunView run = runs.items().get(0);
        assertThat(run.triggerType()).isEqualTo("SCHEDULED");
        assertThat(run.triggerUserId()).isEqualTo(OWNER);
        assertThat(run.status()).isEqualTo("SUCCEEDED");
        assertThat(run.summary()).contains(runTraceId(run));
        assertThat((Map<?, ?>) run.evidence()).isNotNull();
        Map<?, ?> evidence = (Map<?, ?>) run.evidence();
        assertThat(evidence.get("ownerId")).isEqualTo((int) OWNER);
        assertThat(evidence.get("domainCode")).isEqualTo("GLOBAL");
        assertThat(evidence.get("analysisMode")).isEqualTo("DETERMINISTIC_LOCAL_READ_ONLY");
    }

    @Test
    void failedManualRunCanBeRerunOnlyByOwnerAndCreatesNewEvidence() {
        setUser(OWNER, "ANALYST");
        SkillService.SkillView skill = skills.create(input("rerun_skill", "手动分析", false));
        when(queries.execute(anyString(), any(), anyString(), anyString(), anyInt()))
                .thenThrow(new RuntimeException("connection failed password=do-not-leak"));
        SkillService.SkillRunView failed = skills.run(skill.id());
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.errorMessage()).doesNotContain("do-not-leak");
        assertThat(AuthContext.current().id()).isEqualTo(OWNER);

        setUser(OTHER, "ANALYST");
        assertThatThrownBy(() -> skills.rerun(failed.id())).isInstanceOf(ApiException.class);
        setUser(OWNER, "ANALYST");
        successfulQuery();
        SkillService.SkillRunView rerun = skills.rerun(failed.id());
        assertThat(rerun.id()).isNotEqualTo(failed.id());
        assertThat(rerun.triggerType()).isEqualTo("RERUN");
        assertThat(rerun.triggerUserId()).isEqualTo(OWNER);
        assertThat(rerun.status()).isEqualTo("SUCCEEDED");
        assertThat(((Map<?, ?>) rerun.evidence()).get("rerunOfRunId")).isEqualTo((int) failed.id());
        assertThatThrownBy(() -> skills.rerun(rerun.id())).isInstanceOf(ApiException.class)
                .hasMessageContaining("FAILED");
        assertThat(skills.runs(skill.id(), 1, 1).total()).isEqualTo(2);
        assertThat(skills.runs(skill.id(), 1, 1).items()).hasSize(1);
    }

    private void successfulQuery() {
        org.mockito.Mockito.reset(queries);
        when(queries.execute(anyString(), any(), anyString(), anyString(), anyInt())).thenReturn(result());
    }

    private QueryExecutionService.QueryResult result() {
        return new QueryExecutionService.QueryResult("trace-automation-test", "SELECT SUM(net_amount) FROM sales_order",
                List.of("revenue"), List.of(List.of(123.45)), 1, 1, null, 2, false);
    }

    private static String runTraceId(SkillService.SkillRunView run) {
        return String.valueOf(((Map<?, ?>) run.evidence()).get("traceId"));
    }

    private static SkillService.SkillInput input(String code, String name, boolean enabled) {
        return new SkillService.SkillInput(code, name, "ANALYSIS", Map.of("question", "销售概览"), "GLOBAL", 3600,
                enabled);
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
