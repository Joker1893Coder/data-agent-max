/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded real HTTP transport for Airflow API v1 and DolphinScheduler read APIs. */
@Component
public class OrchestrationConnectorClient {

    private static final int MAX_RESPONSE_BYTES = 2_000_000;

    private final ObjectMapper objectMapper;

    private final HttpClient httpClient;

    private final Duration timeout;

    public OrchestrationConnectorClient(ObjectMapper objectMapper,
            @Value("${max.orchestration.connector.timeout-ms:5000}") long timeoutMs) {
        if (timeoutMs < 100 || timeoutMs > 60_000) {
            throw new IllegalArgumentException("调度器连接超时必须在 100 到 60000 毫秒之间");
        }
        this.objectMapper = objectMapper;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.timeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** HTTPS is mandatory except for literal loopback development endpoints. */
    public static String normalizeBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (host == null || host.isBlank() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !("https".equals(scheme) || "http".equals(scheme))) {
                throw new IllegalArgumentException("调度器地址必须是无凭据、查询参数或片段的 HTTP(S) 地址");
            }
            if ("http".equals(scheme) && !isLoopback(host)) {
                throw new IllegalArgumentException("非 loopback 调度器地址必须使用 HTTPS");
            }
            String path = uri.getPath() == null ? "" : uri.getPath().trim();
            while (path.endsWith("/") && !path.isEmpty()) {
                path = path.substring(0, path.length() - 1);
            }
            if (path.contains("..")) {
                throw new IllegalArgumentException("调度器地址路径无效");
            }
            return new URI(scheme, null, host, uri.getPort(), path, null, null).toASCIIString();
        }
        catch (URISyntaxException exception) {
            throw new IllegalArgumentException("调度器地址格式无效");
        }
    }

    public RemoteTest test(ConnectorConnection connection) {
        if ("AIRFLOW".equals(connection.tool())) {
            JsonNode version = request(connection, "GET", "/api/v1/version", null);
            return new RemoteTest(requiredText(version, "version", 80));
        }
        JsonNode projects = request(connection, "GET", "/dolphinscheduler/projects/list-paging?pageNo=1&pageSize=1", null);
        requireDolphinSuccess(projects);
        return new RemoteTest("DolphinScheduler projects/list-paging");
    }

    public RemoteSnapshot sync(ConnectorConnection connection) {
        return "AIRFLOW".equals(connection.tool()) ? airflowSnapshot(connection) : dolphinSnapshot(connection);
    }

    public RemoteMutation setAirflowPaused(ConnectorConnection connection, String dagId, boolean paused) {
        JsonNode response = request(connection, "PATCH", "/api/v1/dags/" + pathSegment(dagId),
                Map.of("is_paused", paused));
        return new RemoteMutation(firstText(response, "dag_id", "dagId"));
    }

    public RemoteMutation triggerAirflowDagRun(ConnectorConnection connection, String dagId) {
        JsonNode response = request(connection, "POST", "/api/v1/dags/" + pathSegment(dagId) + "/dagRuns", Map.of());
        return new RemoteMutation(firstText(response, "dag_run_id", "dagRunId"));
    }

    public RemoteMutation clearAirflowTasks(ConnectorConnection connection, String dagId, String dagRunId,
            List<String> taskIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dry_run", false);
        body.put("task_ids", taskIds);
        body.put("include_downstream", false);
        body.put("include_subdags", false);
        body.put("include_parentdag", false);
        body.put("only_failed", false);
        body.put("reset_dag_runs", true);
        body.put("dag_run_id", dagRunId);
        request(connection, "POST", "/api/v1/dags/" + pathSegment(dagId) + "/clearTaskInstances", body);
        return new RemoteMutation(dagRunId);
    }

    private RemoteSnapshot airflowSnapshot(ConnectorConnection connection) {
        JsonNode response = request(connection, "GET", "/api/v1/dags?limit=100&offset=0", null);
        JsonNode dags = response.get("dags");
        if (dags == null || !dags.isArray()) {
            throw new ConnectorException("Airflow API v1 响应缺少 dags 数组");
        }
        List<RemoteWorkflow> workflows = new ArrayList<>();
        for (JsonNode dag : dags) {
            String dagId = requiredText(dag, "dag_id", 120);
            JsonNode taskResponse = request(connection, "GET", "/api/v1/dags/" + pathSegment(dagId) + "/tasks", null);
            JsonNode tasks = taskResponse.get("tasks");
            if (tasks == null || !tasks.isArray()) {
                throw new ConnectorException("Airflow API v1 响应缺少 tasks 数组");
            }
            List<RemoteTask> remoteTasks = new ArrayList<>();
            for (JsonNode task : tasks) {
                String taskId = requiredText(task, "task_id", 120);
                List<String> downstream = new ArrayList<>();
                JsonNode downstreamIds = task.get("downstream_task_ids");
                if (downstreamIds != null && downstreamIds.isArray()) {
                    downstreamIds.forEach(value -> {
                        if (value.isTextual() && value.textValue().length() <= 120) {
                            downstream.add(value.textValue());
                        }
                    });
                }
                String type = bounded(firstText(task, "operator_name", "class_ref"), 40);
                String definition = "{\"source\":\"AIRFLOW_API_V1\",\"rawDefinitionStored\":false}";
                remoteTasks.add(new RemoteTask(taskId, taskId, type == null ? "REMOTE" : bounded(type, 40),
                        definition, List.copyOf(downstream)));
            }
            workflows.add(new RemoteWorkflow(dagId, bounded(firstText(dag, "dag_display_name", "dag_id"), 160),
                    bounded(firstText(dag, "description"), 2000), schedule(dag.get("schedule_interval")),
                    dag.path("is_paused").asBoolean(true), List.copyOf(remoteTasks)));
        }
        return new RemoteSnapshot(workflows);
    }

    private RemoteSnapshot dolphinSnapshot(ConnectorConnection connection) {
        JsonNode response = request(connection, "GET",
                "/dolphinscheduler/projects/list-paging?pageNo=1&pageSize=100", null);
        requireDolphinSuccess(response);
        List<JsonNode> projects = dolphinRows(response);
        List<RemoteWorkflow> workflows = new ArrayList<>();
        for (JsonNode project : projects) {
            JsonNode codeNode = project.get("code");
            if (codeNode == null || !codeNode.canConvertToLong()) {
                throw new ConnectorException("DolphinScheduler 项目响应缺少 code");
            }
            long projectCode = codeNode.longValue();
            JsonNode definitions = request(connection, "GET", "/dolphinscheduler/projects/" + projectCode
                    + "/process-definition/list-paging?pageNo=1&pageSize=100", null);
            requireDolphinSuccess(definitions);
            for (JsonNode definition : dolphinRows(definitions)) {
                JsonNode process = definition.has("processDefinition") ? definition.get("processDefinition") : definition;
                String code = requiredText(process, "code", 120);
                String name = bounded(firstText(process, "name"), 160);
                workflows.add(new RemoteWorkflow("ds-" + code, name == null ? "DolphinScheduler " + code : name,
                        bounded(firstText(process, "description"), 2000), null,
                        "OFFLINE".equalsIgnoreCase(firstText(process, "releaseState")), List.of()));
            }
        }
        return new RemoteSnapshot(workflows);
    }

    private JsonNode request(ConnectorConnection connection, String method, String path, Object body) {
        URI endpoint = URI.create(normalizeBaseUrl(connection.baseUrl()) + path);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Accept", "application/json").header("Authorization", authorization(connection));
            if (body == null) {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            else {
                builder.header("Content-Type", "application/json").method(method,
                        HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            }
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.body() != null && response.body().getBytes(StandardCharsets.UTF_8).length > MAX_RESPONSE_BYTES) {
                throw new ConnectorException("调度器响应超过 2 MB 安全限制");
            }
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                if (status >= 300 && status < 400) {
                    throw new ConnectorException("调度器返回重定向，已按安全策略拒绝");
                }
                String message = switch (status) {
                    case 401, 403 -> "调度器认证或权限校验失败";
                    case 404 -> "调度器版本化 API 路径不存在";
                    case 408, 429 -> "调度器请求超时或过于频繁";
                    default -> "调度器返回 HTTP " + status;
                };
                throw new ConnectorException(message);
            }
            return objectMapper.readTree(response.body());
        }
        catch (java.net.http.HttpTimeoutException exception) {
            throw new ConnectorException("连接调度器超时", exception);
        }
        catch (IOException exception) {
            throw new ConnectorException("无法连接调度器或响应不是有效 JSON", exception);
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ConnectorException("调度器请求已中断", exception);
        }
    }

    private static String authorization(ConnectorConnection connection) {
        if (connection.secret() == null || connection.secret().isBlank()) {
            throw new ConnectorException("调度器凭据未配置");
        }
        if ("BASIC".equals(connection.authType())) {
            if (connection.username() == null || connection.username().isBlank()) {
                throw new ConnectorException("Basic 认证必须配置用户名");
            }
            String basic = connection.username() + ":" + connection.secret();
            return "Basic " + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8));
        }
        return "Bearer " + connection.secret();
    }

    private static void requireDolphinSuccess(JsonNode response) {
        if (response == null || !response.path("success").asBoolean(true) || response.path("code").asInt(0) != 0) {
            throw new ConnectorException("DolphinScheduler 只读 API 返回失败");
        }
    }

    private static List<JsonNode> dolphinRows(JsonNode response) {
        JsonNode data = response.get("data");
        JsonNode rows = data == null ? null : data.get("totalList");
        if (rows == null) {
            rows = data == null ? null : data.get("records");
        }
        if (rows == null || !rows.isArray()) {
            throw new ConnectorException("DolphinScheduler 响应缺少分页记录");
        }
        List<JsonNode> result = new ArrayList<>();
        rows.forEach(result::add);
        return result;
    }

    private static String schedule(JsonNode schedule) {
        if (schedule == null || schedule.isNull()) {
            return null;
        }
        if (schedule.isTextual()) {
            return bounded(schedule.textValue(), 120);
        }
        return bounded(firstText(schedule, "value", "expression"), 120);
    }

    private static String requiredText(JsonNode node, String field, int max) {
        String value = firstText(node, field);
        if (value == null || value.isBlank()) {
            throw new ConnectorException("调度器响应缺少必要字段 " + field);
        }
        if (value.length() > max) {
            throw new ConnectorException("调度器响应字段超出长度限制");
        }
        return value;
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isValueNode() && !value.isNull() && !value.asText().isBlank()) {
                return value.asText().trim();
            }
        }
        return null;
    }

    private static String bounded(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String pathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static boolean isLoopback(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if ("localhost".equals(normalized) || "::1".equals(normalized) || "0:0:0:0:0:0:0:1".equals(normalized)) {
            return true;
        }
        String[] octets = normalized.split("\\.", -1);
        if (octets.length != 4 || !"127".equals(octets[0])) {
            return false;
        }
        for (String octet : octets) {
            try {
                if (octet.isEmpty() || octet.length() > 3 || Integer.parseInt(octet) < 0
                        || Integer.parseInt(octet) > 255) {
                    return false;
                }
            }
            catch (NumberFormatException exception) {
                return false;
            }
        }
        return true;
    }

    public record ConnectorConnection(String tool, String baseUrl, String authType, String username, String secret) {
        @Override
        public String toString() {
            return "ConnectorConnection[tool=" + tool + ", authType=" + authType + ", username=***, secret=***]";
        }
    }

    public record RemoteTest(String version) {
    }

    public record RemoteMutation(String remoteReference) {
    }

    public record RemoteTask(String taskKey, String name, String taskType, String definitionJson,
            List<String> downstreamTaskIds) {
        public RemoteTask {
            downstreamTaskIds = List.copyOf(downstreamTaskIds);
        }
    }

    public record RemoteWorkflow(String remoteId, String name, String description, String scheduleCron, boolean paused,
            List<RemoteTask> tasks) {
        public RemoteWorkflow {
            tasks = List.copyOf(tasks);
        }
    }

    public record RemoteSnapshot(List<RemoteWorkflow> workflows) {
        public RemoteSnapshot {
            workflows = List.copyOf(workflows);
        }
    }

    /** Safe message only; response bodies, credentials and URLs are never copied. */
    public static class ConnectorException extends RuntimeException {
        public ConnectorException(String message) {
            super(message);
        }

        public ConnectorException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
