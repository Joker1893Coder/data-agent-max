/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrchestrationConnectorClientTest {

    private HttpServer server;

    private OrchestrationConnectorClient client;

    private String baseUrl;

    private final List<String> requests = new ArrayList<>();

    private final List<String> authorizations = new ArrayList<>();

    private final List<String> bodies = new ArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            requests.add(exchange.getRequestMethod() + " " + path
                    + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery()));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (path.startsWith("/error/")) {
                respond(exchange, 500, "{\"message\":\"airflow-secret must not leak\"}");
                return;
            }
            if (path.startsWith("/redirect/")) {
                exchange.getResponseHeaders().set("Location", "http://127.0.0.1:1/stolen");
                respond(exchange, 302, "{}");
                return;
            }
            String body = switch (exchange.getRequestMethod() + " " + path) {
                case "GET /api/v1/version" -> "{\"version\":\"2.10.5\"}";
                case "GET /api/v1/dags" -> "{\"dags\":[{\"dag_id\":\"sales_daily\",\"description\":\"daily\","
                        + "\"is_paused\":false,\"schedule_interval\":{\"value\":\"0 0 * * *\"}}]}";
                case "GET /api/v1/dags/sales_daily/tasks" -> "{\"tasks\":[{\"task_id\":\"extract\","
                        + "\"operator_name\":\"PythonOperator\",\"downstream_task_ids\":[\"load\"]},{\"task_id\":\"load\","
                        + "\"operator_name\":\"PythonOperator\",\"downstream_task_ids\":[]}]}";
                case "PATCH /api/v1/dags/sales_daily" -> "{\"dag_id\":\"sales_daily\",\"is_paused\":false}";
                case "POST /api/v1/dags/sales_daily/dagRuns" -> "{\"dag_run_id\":\"manual__2026-01-01\"}";
                case "POST /api/v1/dags/sales_daily/clearTaskInstances" -> "{\"task_instances\":[]}";
                case "GET /dolphinscheduler/projects/list-paging" -> "{\"code\":0,\"data\":{\"totalList\":[{\"code\":11}]}}";
                case "GET /dolphinscheduler/projects/11/process-definition/list-paging" -> "{\"code\":0,"
                        + "\"data\":{\"totalList\":[{\"processDefinition\":{\"code\":101,\"name\":\"ds daily\","
                        + "\"releaseState\":\"ONLINE\"}}]}}";
                default -> null;
            };
            if (body == null) {
                respond(exchange, 404, "{\"message\":\"not found\"}");
            }
            else {
                respond(exchange, 200, body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new OrchestrationConnectorClient(new ObjectMapper(), 2_000);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void airflowUsesVersionedReadAndMutationApisWithBasicAuthAndRealTopology() {
        OrchestrationConnectorClient.ConnectorConnection connection = new OrchestrationConnectorClient.ConnectorConnection(
                "AIRFLOW", baseUrl, "BASIC", "airflow-read", "airflow-secret");

        assertThat(client.test(connection).version()).isEqualTo("2.10.5");
        OrchestrationConnectorClient.RemoteSnapshot snapshot = client.sync(connection);
        assertThat(snapshot.workflows()).hasSize(1);
        assertThat(snapshot.workflows().get(0).tasks()).extracting(OrchestrationConnectorClient.RemoteTask::taskKey)
                .containsExactly("extract", "load");
        assertThat(snapshot.workflows().get(0).tasks().get(0).downstreamTaskIds()).containsExactly("load");
        assertThat(snapshot.workflows().get(0).tasks().get(0).definitionJson()).doesNotContain("airflow-secret");
        assertThat(client.setAirflowPaused(connection, "sales_daily", false).remoteReference()).isEqualTo("sales_daily");
        assertThat(client.triggerAirflowDagRun(connection, "sales_daily").remoteReference())
                .isEqualTo("manual__2026-01-01");
        client.clearAirflowTasks(connection, "sales_daily", "manual__2026-01-01", List.of("extract", "load"));

        String basic = "Basic " + Base64.getEncoder()
                .encodeToString("airflow-read:airflow-secret".getBytes(StandardCharsets.UTF_8));
        assertThat(authorizations).containsOnly(basic);
        assertThat(requests).contains("GET /api/v1/version", "GET /api/v1/dags?limit=100&offset=0",
                "GET /api/v1/dags/sales_daily/tasks", "PATCH /api/v1/dags/sales_daily",
                "POST /api/v1/dags/sales_daily/dagRuns", "POST /api/v1/dags/sales_daily/clearTaskInstances");
        assertThat(bodies).anySatisfy(body -> assertThat(body).contains("\"task_ids\":[\"extract\",\"load\"]")
                .contains("\"include_downstream\":false").contains("\"dry_run\":false"));
        assertThat(connection.toString()).doesNotContain("airflow-secret", "airflow-read");
    }

    @Test
    void dolphinSchedulerUsesRealPagedReadApiAndBearerToken() {
        OrchestrationConnectorClient.ConnectorConnection connection = new OrchestrationConnectorClient.ConnectorConnection(
                "DOLPHIN_SCHEDULER", baseUrl, "BEARER", null, "ds-token");

        assertThat(client.test(connection).version()).contains("list-paging");
        assertThat(client.sync(connection).workflows()).extracting(OrchestrationConnectorClient.RemoteWorkflow::remoteId)
                .containsExactly("ds-101");
        assertThat(authorizations).containsOnly("Bearer ds-token");
        assertThat(requests).contains("GET /dolphinscheduler/projects/list-paging?pageNo=1&pageSize=100",
                "GET /dolphinscheduler/projects/11/process-definition/list-paging?pageNo=1&pageSize=100");
    }

    @Test
    void urlRedirectAndErrorPoliciesNeverLeakSecretsOrRemoteBodies() {
        assertThat(OrchestrationConnectorClient.normalizeBaseUrl("http://localhost:8080/"))
                .isEqualTo("http://localhost:8080");
        assertThatThrownBy(() -> OrchestrationConnectorClient.normalizeBaseUrl("http://airflow.example.com"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS");
        assertThatThrownBy(() -> OrchestrationConnectorClient.normalizeBaseUrl("http://127.evil.com"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS");
        assertThatThrownBy(() -> OrchestrationConnectorClient.normalizeBaseUrl("https://user:airflow-secret@example.com"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("airflow-secret");
        OrchestrationConnectorClient.ConnectorConnection error = new OrchestrationConnectorClient.ConnectorConnection(
                "AIRFLOW", baseUrl + "/error", "BEARER", null, "airflow-secret");
        assertThatThrownBy(() -> client.test(error)).isInstanceOf(OrchestrationConnectorClient.ConnectorException.class)
                .hasMessage("调度器返回 HTTP 500").satisfies(exception -> assertThat(exception.getMessage())
                        .doesNotContain("airflow-secret").doesNotContain("must not leak"));
        OrchestrationConnectorClient.ConnectorConnection redirect = new OrchestrationConnectorClient.ConnectorConnection(
                "AIRFLOW", baseUrl + "/redirect", "BEARER", null, "airflow-secret");
        assertThatThrownBy(() -> client.test(redirect)).isInstanceOf(OrchestrationConnectorClient.ConnectorException.class)
                .hasMessageContaining("重定向");
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
