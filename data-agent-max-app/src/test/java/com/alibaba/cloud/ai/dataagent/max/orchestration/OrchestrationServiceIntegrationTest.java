/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.OrchestrationDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.domain.DomainService;
import com.alibaba.cloud.ai.dataagent.max.permission.PermissionCatalog;
import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrchestrationServiceIntegrationTest {

    private static final String SECRET = "orchestration-test-secret";

    private JdbcTemplate jdbc;

    private OrchestrationConnectorClient connector;

    private DomainService domains;

    private OrchestrationService service;

    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:orchestration-" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(dataSource);
        createSchema();
        jdbc.update("INSERT INTO app_user(id,username) VALUES(1,'admin'),(2,'analyst'),(3,'viewer')");
        connector = mock(OrchestrationConnectorClient.class);
        domains = mock(DomainService.class);
        when(domains.accessibleDomainCodes()).thenReturn(List.of("GLOBAL", "SALES"));
        objectMapper = new ObjectMapper().findAndRegisterModules();
        SecretCipher cipher = new SecretCipher() {
            @Override
            public String encrypt(String plainText) {
                return plainText == null ? null
                        : "v1:" + Base64.getEncoder().encodeToString(plainText.getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public String decrypt(String cipherText) {
                return cipherText == null ? null
                        : new String(Base64.getDecoder().decode(cipherText.substring(3)), StandardCharsets.UTF_8);
            }
        };
        service = new OrchestrationService(jdbc, cipher, domains,
                new TaskLineageParser(objectMapper, new QueryGuard()), connector, objectMapper, true);
        user(1L, "ADMIN");
    }

    @AfterEach
    void clearUser() {
        AuthContext.clear();
    }

    @Test
    void dagCycleLineageRetryDownstreamRunsAndAuditAreReal() {
        OrchestrationService.WorkflowView workflow = workflow("sales_dag");
        OrchestrationService.TaskView a = task(workflow.id(), "a", "SQL",
                "{\"sql\":\"SELECT id FROM customer LIMIT 10\"}");
        OrchestrationService.TaskView b = task(workflow.id(), "b", "SQL",
                "{\"sql\":\"SELECT id FROM sales_order LIMIT 10\"}");
        OrchestrationService.TaskView c = task(workflow.id(), "c", "PYTHON", "{\"script\":\"demo\"}");
        OrchestrationService.TaskView d = task(workflow.id(), "d", "SQL",
                "{\"sql\":\"SELECT id FROM product LIMIT 10\"}");
        dependency(workflow.id(), a, b);
        dependency(workflow.id(), a, c);
        dependency(workflow.id(), b, d);
        dependency(workflow.id(), c, d);

        assertThatThrownBy(() -> dependency(workflow.id(), a, b)).isInstanceOf(ApiException.class)
                .hasMessageContaining("重复");
        assertThatThrownBy(() -> dependency(workflow.id(), d, a)).isInstanceOf(ApiException.class)
                .hasMessageContaining("环");
        OrchestrationService.LineageView lineage = service.lineage(workflow.id());
        assertThat(lineage.tables()).containsExactly("customer", "sales_order", "product");
        assertThat(lineage.sqlExecuted()).isFalse();
        assertThat(lineage.tasks()).allSatisfy(task -> {
            if (task.taskKey().equals("c")) {
                assertThat(task.queryGuardAccepted()).isFalse();
            }
            else {
                assertThat(task.queryGuardAccepted()).isTrue();
            }
        });

        OrchestrationService.OperationResult downstream = service.retryDownstream(a.id(), null, true);
        assertThat(downstream.operation().dryRun()).isTrue();
        assertThat(downstream.remoteChanged()).isFalse();
        assertThat(downstream.affectedTasks()).extracting(OrchestrationService.AffectedTask::taskKey)
                .containsExactly("a", "b", "c", "d");
        String firstRun = downstream.operation().runId();
        assertThat(service.runs(workflow.id(), PageRequest.of(1, 20)).items()).extracting(OrchestrationService.RunView::id)
                .containsExactly(firstRun);
        OrchestrationService.OperationResult retry = service.retryWorkflow(workflow.id(), true);
        assertThat(service.runs(workflow.id(), PageRequest.of(1, 20)).items()).extracting(OrchestrationService.RunView::id)
                .containsExactly(retry.operation().runId(), firstRun);
        assertThat(service.operations(workflow.id(), PageRequest.of(1, 20)).items()).hasSize(2)
                .allSatisfy(operation -> assertThat(operation.operatorId()).isEqualTo(1L));
        assertThat(service.plan(workflow.id(), "review sales flow").autoPublished()).isFalse();
        assertThat(service.plan(workflow.id(), null).status()).isEqualTo("REVIEW_REQUIRED");
        verifyNoInteractions(connector);
    }

    @Test
    void connectionSecretsDemoDryRunAndDolphinUnsupportedAreAudited() throws Exception {
        OrchestrationService.ConnectionView airflow = service.createConnection(new OrchestrationService.ConnectionInput(
                "production airflow", "AIRFLOW", "https://airflow.example.com", "BASIC", "reader", SECRET, true));
        String stored = jdbc.queryForObject("SELECT secret_secret FROM orchestration_connection WHERE id=?", String.class,
                airflow.id());
        assertThat(stored).startsWith("v1:").doesNotContain(SECRET);
        assertThat(objectMapper.writeValueAsString(airflow)).doesNotContain(SECRET, "secret_secret", "secret\"");
        when(connector.test(any())).thenReturn(new OrchestrationConnectorClient.RemoteTest("2.10.5"));
        assertThat(service.testConnection(airflow.id()).status()).isEqualTo("OK");
        assertThat(service.testConnection(airflow.id()).dryRun()).isFalse();

        OrchestrationService.ConnectionView demo = service.createConnection(new OrchestrationService.ConnectionInput(
                "[DEMO] local", "AIRFLOW", "https://demo.invalid", "BEARER", null, null, true));
        clearInvocations(connector);
        assertThat(service.testConnection(demo.id()).status()).isEqualTo("DEMO_DRY_RUN");
        assertThat(service.syncConnection(demo.id()).dryRun()).isTrue();
        verifyNoInteractions(connector);

        OrchestrationService.ConnectionView dolphin = service.createConnection(new OrchestrationService.ConnectionInput(
                "production dolphin", "DOLPHIN_SCHEDULER", "https://ds.example.com", "BEARER", null, SECRET, true));
        OrchestrationService.WorkflowView dsWorkflow = service.createWorkflow(new OrchestrationService.WorkflowInput(
                "ds_daily", "DS daily", null, "GLOBAL", dolphin.id(), null));
        OrchestrationService.OperationResult unsupported = service.retryWorkflow(dsWorkflow.id(), false);
        assertThat(unsupported.operation().status()).isEqualTo(OrchestrationService.UNSUPPORTED_REMOTE_OPERATION);
        assertThat(unsupported.operation().dryRun()).isTrue();
        assertThat(unsupported.remoteChanged()).isFalse();
        assertThat(service.operations(dsWorkflow.id(), PageRequest.of(1, 20)).items()).hasSize(1);
        verifyNoInteractions(connector);
    }

    @Test
    void airflowMutationAndSyncUseRealResponsesAndAreIdempotent() {
        OrchestrationService.ConnectionView connection = service.createConnection(new OrchestrationService.ConnectionInput(
                "airflow", "AIRFLOW", "https://airflow.example.com", "BEARER", null, SECRET, true));
        when(connector.setAirflowPaused(any(), anyString(), anyBoolean()))
                .thenReturn(new OrchestrationConnectorClient.RemoteMutation("sales_daily"));
        when(connector.triggerAirflowDagRun(any(), anyString()))
                .thenReturn(new OrchestrationConnectorClient.RemoteMutation("manual__2026"));
        OrchestrationService.WorkflowView workflow = service.createWorkflow(new OrchestrationService.WorkflowInput(
                "sales_daily", "Sales", null, "GLOBAL", connection.id(), null));
        task(workflow.id(), "extract", "PYTHON", "{\"script\":\"demo\"}");
        assertThat(service.lifecycle(workflow.id(), "PUBLISH", false).operation().dryRun()).isTrue();
        OrchestrationService.OperationResult enabled = service.lifecycle(workflow.id(), "ENABLE", false);
        assertThat(enabled.operation().status()).isEqualTo("SUCCESS");
        assertThat(enabled.remoteChanged()).isTrue();
        verify(connector).setAirflowPaused(any(), eq("sales_daily"), eq(false));
        OrchestrationService.OperationResult retry = service.retryWorkflow(workflow.id(), false);
        assertThat(retry.operation().status()).isEqualTo("SUCCESS");
        assertThat(retry.remoteChanged()).isTrue();
        assertThat(service.runs(workflow.id(), PageRequest.of(1, 20)).items().get(0).status()).isEqualTo("QUEUED");

        OrchestrationConnectorClient.RemoteSnapshot snapshot = new OrchestrationConnectorClient.RemoteSnapshot(List.of(
                new OrchestrationConnectorClient.RemoteWorkflow("remote_daily", "Remote", "actual response", null, true,
                        List.of(new OrchestrationConnectorClient.RemoteTask("extract", "Extract", "PythonOperator", "{}", 
                                        List.of("load")),
                                new OrchestrationConnectorClient.RemoteTask("load", "Load", "PythonOperator", "{}",
                                        List.of())))));
        when(connector.sync(any())).thenReturn(snapshot);
        assertThat(service.syncConnection(connection.id()).status()).isEqualTo("OK");
        assertThat(service.syncConnection(connection.id()).tasks()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow WHERE code='remote_daily'", Long.class)).isEqualTo(1);
        Long remoteId = jdbc.queryForObject("SELECT id FROM workflow WHERE code='remote_daily'", Long.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_task WHERE workflow_id=?", Long.class, remoteId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_dependency WHERE workflow_id=?", Long.class, remoteId))
                .isEqualTo(1);
    }

    @Test
    void ownerAndDomainChecksFailClosedAndPermissionRoutesAreExplicit() {
        OrchestrationService.WorkflowView workflow = service.createWorkflow(new OrchestrationService.WorkflowInput(
                "sales_private", "Private", null, "SALES", null, null));
        doAnswer(invocation -> {
            if (AuthContext.current().id() == 3L) {
                throw ApiException.forbidden("no domain read");
            }
            return null;
        }).when(domains).requireDomainRead("SALES");
        doAnswer(invocation -> {
            if (AuthContext.current().id() == 2L) {
                throw ApiException.forbidden("no domain write");
            }
            return null;
        }).when(domains).requireDomainWrite("SALES");

        user(3L, "VIEWER");
        assertThatThrownBy(() -> service.workflow(workflow.id())).isInstanceOf(ApiException.class)
                .hasMessageContaining("no domain read");
        user(2L, "ANALYST");
        assertThatThrownBy(() -> service.updateWorkflow(workflow.id(), new OrchestrationService.WorkflowInput(
                "sales_private", "Changed", null, "SALES", null, null))).isInstanceOf(ApiException.class)
                .hasMessageContaining("no domain write");
        assertThat(PermissionCatalog.endpoint("GET", "/api/orchestration/workflows/1/runs")).isPresent()
                .get().satisfies(permission -> assertThat(permission.action()).isEqualTo("view"));
        assertThat(PermissionCatalog.endpoint("POST", "/api/orchestration/workflows/1/retry")).isPresent()
                .get().satisfies(permission -> assertThat(permission.action()).isEqualTo("execute"));
        assertThat(PermissionCatalog.endpoint("POST", "/api/orchestration/unknown")).isEmpty();
    }

    @Test
    void demoSeedHasRequiredCardinalitiesAndIsIdempotentWithoutOutboundCalls() throws Exception {
        OrchestrationDemoSeedService seed = new OrchestrationDemoSeedService(jdbc, true, true);
        seed.run(new DefaultApplicationArguments());
        seed.run(new DefaultApplicationArguments());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_task", Long.class)).isEqualTo(22);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_dependency", Long.class)).isEqualTo(19);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_run", Long.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_operation", Long.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_run WHERE status='DEMO_DRY_RUN'", Long.class))
                .isEqualTo(6);
        verifyNoInteractions(connector);
    }

    private OrchestrationService.WorkflowView workflow(String code) {
        return service.createWorkflow(new OrchestrationService.WorkflowInput(code, code, null, "GLOBAL", null, null));
    }

    private OrchestrationService.TaskView task(long workflowId, String key, String type, String definition) {
        return service.createTask(workflowId, new OrchestrationService.TaskInput(key, key, type, definition));
    }

    private void dependency(long workflowId, OrchestrationService.TaskView upstream,
            OrchestrationService.TaskView downstream) {
        service.createDependency(workflowId,
                new OrchestrationService.DependencyInput(upstream.id(), downstream.id(), "SUCCESS"));
    }

    private void user(long id, String role) {
        AuthContext.set(new AuthenticatedSession(new CurrentUser(id, "user" + id, "User " + id, role, "*"), "csrf",
                Instant.now().plusSeconds(3600)));
    }

    private void createSchema() {
        jdbc.execute("CREATE TABLE app_user(id BIGINT PRIMARY KEY,username VARCHAR(64))");
        jdbc.execute("CREATE TABLE orchestration_connection(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "name VARCHAR(160) NOT NULL,tool VARCHAR(40) NOT NULL,base_url VARCHAR(1000) NOT NULL,"
                + "username VARCHAR(120),secret_secret VARCHAR(1000),enabled BOOLEAN NOT NULL DEFAULT TRUE,"
                + "status VARCHAR(30) NOT NULL DEFAULT 'UNKNOWN',last_message VARCHAR(1000),last_tested_at TIMESTAMP,"
                + "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE workflow(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "code VARCHAR(80) NOT NULL UNIQUE,name VARCHAR(160) NOT NULL,description VARCHAR(2000),"
                + "owner_id BIGINT NOT NULL REFERENCES app_user(id),domain_code VARCHAR(80) NOT NULL DEFAULT 'GLOBAL',"
                + "connection_id BIGINT REFERENCES orchestration_connection(id),status VARCHAR(30) NOT NULL DEFAULT 'DRAFT',"
                + "enabled BOOLEAN NOT NULL DEFAULT FALSE,schedule_cron VARCHAR(120),created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE workflow_task(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "workflow_id BIGINT NOT NULL REFERENCES workflow(id),task_key VARCHAR(120) NOT NULL,name VARCHAR(200) NOT NULL,"
                + "task_type VARCHAR(40) NOT NULL,definition_json CLOB,owner_id BIGINT NOT NULL REFERENCES app_user(id),"
                + "status VARCHAR(30) NOT NULL DEFAULT 'DRAFT',created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,CONSTRAINT uq_workflow_task_key UNIQUE(workflow_id,task_key))");
        jdbc.execute("CREATE TABLE workflow_dependency(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "workflow_id BIGINT NOT NULL REFERENCES workflow(id),upstream_task_id BIGINT NOT NULL REFERENCES workflow_task(id),"
                + "downstream_task_id BIGINT NOT NULL REFERENCES workflow_task(id),dependency_type VARCHAR(40) NOT NULL DEFAULT 'SUCCESS',"
                + "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,CONSTRAINT uq_workflow_dependency "
                + "UNIQUE(workflow_id,upstream_task_id,downstream_task_id))");
        jdbc.execute("CREATE TABLE workflow_run(id VARCHAR(36) PRIMARY KEY,workflow_id BIGINT NOT NULL REFERENCES workflow(id),"
                + "trigger_type VARCHAR(30) NOT NULL,trigger_user_id BIGINT,status VARCHAR(30) NOT NULL,"
                + "started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,finished_at TIMESTAMP,evidence_json CLOB,error_message VARCHAR(1000))");
        jdbc.execute("CREATE TABLE workflow_operation(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "workflow_id BIGINT NOT NULL REFERENCES workflow(id),run_id VARCHAR(36),operation_type VARCHAR(40) NOT NULL,"
                + "target_task_id BIGINT,status VARCHAR(30) NOT NULL,dry_run BOOLEAN NOT NULL DEFAULT TRUE,operator_id BIGINT NOT NULL,"
                + "remote_reference VARCHAR(500),detail VARCHAR(2000),created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
    }
}
