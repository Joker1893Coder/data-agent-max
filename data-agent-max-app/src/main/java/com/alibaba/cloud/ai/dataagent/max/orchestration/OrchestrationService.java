/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.net.URI;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.domain.DomainService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Workflow persistence, connector synchronization, lineage, lifecycle and auditable retries. */
@Service
public class OrchestrationService {

    public static final String UNSUPPORTED_REMOTE_OPERATION = "UNSUPPORTED_REMOTE_OPERATION";

    private static final String CONNECTION_SELECT = "SELECT id,name,tool,base_url,username,secret_secret,enabled,status,"
            + "last_message,last_tested_at,created_at,updated_at FROM orchestration_connection ";

    private static final String WORKFLOW_SELECT = "SELECT id,code,name,description,owner_id,domain_code,connection_id,"
            + "status,enabled,schedule_cron,created_at,updated_at FROM workflow ";

    private final JdbcTemplate jdbc;

    private final SecretCipher cipher;

    private final DomainService domains;

    private final TaskLineageParser lineageParser;

    private final OrchestrationConnectorClient connector;

    private final ObjectMapper objectMapper;

    private final boolean remoteMutationsEnabled;

    public OrchestrationService(JdbcTemplate jdbc, SecretCipher cipher, DomainService domains,
            TaskLineageParser lineageParser, OrchestrationConnectorClient connector, ObjectMapper objectMapper,
            @Value("${max.orchestration.remote-mutations-enabled:false}") boolean remoteMutationsEnabled) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.domains = domains;
        this.lineageParser = lineageParser;
        this.connector = connector;
        this.objectMapper = objectMapper;
        this.remoteMutationsEnabled = remoteMutationsEnabled;
    }

    public PageResponse<ConnectionView> connections(PageRequest request) {
        AuthContext.current();
        long total = count("SELECT COUNT(*) FROM orchestration_connection");
        List<ConnectionView> items = request.offset() >= total ? List.of()
                : jdbc.query(CONNECTION_SELECT + "ORDER BY id LIMIT ? OFFSET ?", this::connectionRow, request.size(),
                        request.offset());
        return PageResponse.of(items, request, total);
    }

    public ConnectionView connection(long id) {
        AuthContext.current();
        return connectionView(findConnection(id));
    }

    @Transactional
    public ConnectionView createConnection(ConnectionInput input) {
        AuthContext.current();
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String name = required(input.name(), 160, "连接名称");
        String tool = tool(input.tool());
        String baseUrl = OrchestrationConnectorClient.normalizeBaseUrl(input.baseUrl());
        String authType = authType(input.authType());
        String username = optional(input.username(), 120, "用户名");
        boolean demo = demo(name, baseUrl);
        validateCredentials(baseUrl, authType, username, input.secret(), demo, true);
        String secret = input.secret() == null || input.secret().isBlank() ? null : cipher.encrypt(input.secret());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("INSERT INTO orchestration_connection(name,tool,"
                    + "base_url,username,secret_secret,enabled,status,last_message) VALUES(?,?,?,?,?,?,?,?)",
                    new String[] { "id" });
            statement.setString(1, name);
            statement.setString(2, tool);
            statement.setString(3, baseUrl);
            statement.setString(4, "BEARER".equals(authType) ? null : username);
            statement.setString(5, secret);
            statement.setBoolean(6, input.enabled() == null || input.enabled());
            statement.setString(7, demo ? "DEMO" : "UNKNOWN");
            statement.setString(8, demo ? "[DEMO] 静态连接，所有操作均为 dryRun，禁止外发" : null);
            return statement;
        }, keys);
        return connection(keys.getKey().longValue());
    }

    @Transactional
    public ConnectionView updateConnection(long id, ConnectionInput input) {
        AuthContext.current();
        StoredConnection existing = findConnection(id);
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String name = required(input.name(), 160, "连接名称");
        String tool = tool(input.tool());
        String baseUrl = input.baseUrl() == null ? existing.baseUrl()
                : OrchestrationConnectorClient.normalizeBaseUrl(input.baseUrl());
        String authType = input.authType() == null ? existing.authType() : authType(input.authType());
        String username = input.username() == null ? existing.username() : optional(input.username(), 120, "用户名");
        String encrypted = existing.secret();
        if (input.secret() != null && !input.secret().isBlank()) {
            encrypted = cipher.encrypt(input.secret());
        }
        boolean demo = demo(name, baseUrl);
        validateCredentials(baseUrl, authType, username, encrypted, demo, false);
        if (baseUrl.isBlank()) {
            username = null;
            encrypted = null;
        }
        jdbc.update("UPDATE orchestration_connection SET name=?,tool=?,base_url=?,username=?,secret_secret=?,"
                + "enabled=?,status=?,last_message=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", name, tool,
                baseUrl, "BEARER".equals(authType) ? null : username, encrypted,
                input.enabled() == null ? existing.enabled() : input.enabled(), demo ? "DEMO" : "UNKNOWN",
                demo ? "[DEMO] 静态连接，所有操作均为 dryRun，禁止外发" : null, id);
        return connection(id);
    }

    @Transactional
    public void deleteConnection(long id) {
        AuthContext.current();
        findConnection(id);
        Long workflows = jdbc.queryForObject("SELECT COUNT(*) FROM workflow WHERE connection_id=?", Long.class, id);
        if (workflows != null && workflows > 0) {
            throw ApiException.badRequest("请先解除工作流与该连接的关联");
        }
        jdbc.update("DELETE FROM orchestration_connection WHERE id=?", id);
    }

    @Transactional
    public ConnectionTestResult testConnection(long id) {
        AuthContext.current();
        StoredConnection connection = findConnection(id);
        if (isDemo(connection)) {
            return persistConnectionTest(connection, "DEMO_DRY_RUN", true,
                    "[DEMO] 未发起网络请求，未改变任何远端状态", null);
        }
        if (!configured(connection)) {
            return persistConnectionTest(connection, "CONFIG_REQUIRED", true,
                    "连接地址或凭据未完整配置，未发起网络请求", null);
        }
        if (!connection.enabled()) {
            return persistConnectionTest(connection, "DISABLED", true, "连接已停用，未发起网络请求", null);
        }
        try {
            OrchestrationConnectorClient.RemoteTest tested = connector.test(remoteConnection(connection));
            return persistConnectionTest(connection, "OK", false,
                    "真实版本化只读 API 连接成功，版本 " + tested.version(), tested.version());
        }
        catch (RuntimeException exception) {
            return persistConnectionTest(connection, "UNAVAILABLE", false, safeConnectorError(exception), null);
        }
    }

    /** A real snapshot is fetched before any upsert; failed requests preserve the old local graph. */
    @Transactional
    public SyncResult syncConnection(long id) {
        CurrentUser user = AuthContext.current();
        StoredConnection connection = findConnection(id);
        if (isDemo(connection)) {
            return new SyncResult(id, "DEMO_DRY_RUN", true, "[DEMO] 未发起网络请求，Demo 图保持不变", 0, 0);
        }
        if (!configured(connection)) {
            return new SyncResult(id, "CONFIG_REQUIRED", true, "连接地址或凭据未完整配置，未发起网络请求", 0, 0);
        }
        if (!connection.enabled()) {
            return new SyncResult(id, "DISABLED", true, "连接已停用，未发起网络请求", 0, 0);
        }
        OrchestrationConnectorClient.RemoteSnapshot snapshot;
        try {
            snapshot = connector.sync(remoteConnection(connection));
        }
        catch (RuntimeException exception) {
            jdbc.update("UPDATE orchestration_connection SET status='UNAVAILABLE',last_message=?,"
                    + "last_tested_at=CURRENT_TIMESTAMP,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    safeConnectorError(exception) + "；旧工作流快照保持不变", id);
            return new SyncResult(id, "UNAVAILABLE", false, "真实同步失败，旧工作流快照保持不变", 0, 0);
        }
        int workflowCount = 0;
        int taskCount = 0;
        for (OrchestrationConnectorClient.RemoteWorkflow remote : snapshot.workflows()) {
            long workflowId = upsertRemoteWorkflow(connection, remote, user.id());
            if (remote.tasks().isEmpty()) {
                workflowCount++;
                continue;
            }
            taskCount += upsertRemoteTasks(workflowId, remote, user.id());
            workflowCount++;
        }
        String message = "真实版本化只读 API 同步完成，导入 " + workflowCount + " 个工作流、" + taskCount + " 个新任务";
        jdbc.update("UPDATE orchestration_connection SET status='OK',last_message=?,last_tested_at=CURRENT_TIMESTAMP,"
                + "updated_at=CURRENT_TIMESTAMP WHERE id=?", message, id);
        return new SyncResult(id, "OK", false, message, workflowCount, taskCount);
    }

    public PageResponse<WorkflowView> workflows(String query, PageRequest request) {
        CurrentUser user = AuthContext.current();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> arguments = new ArrayList<>();
        if (query != null && !query.isBlank()) {
            where.append(" AND (LOWER(code) LIKE ? OR LOWER(name) LIKE ?)");
            String pattern = "%" + query.trim().toLowerCase(Locale.ROOT) + "%";
            arguments.add(pattern);
            arguments.add(pattern);
        }
        if (!user.isAdmin()) {
            List<String> domainCodes = domains.accessibleDomainCodes();
            where.append(" AND (owner_id=?");
            arguments.add(user.id());
            if (domainCodes != null && !domainCodes.isEmpty()) {
                where.append(" OR domain_code IN (").append(String.join(",", domainCodes.stream().map(code -> "?").toList()))
                        .append(")");
                arguments.addAll(domainCodes);
            }
            where.append(")");
        }
        long total = count("SELECT COUNT(*) FROM workflow" + where, arguments);
        List<WorkflowView> items = request.offset() >= total ? List.of()
                : jdbc.query(WORKFLOW_SELECT + where + " ORDER BY id DESC LIMIT ? OFFSET ?", this::workflowRow,
                        appendPage(arguments, request));
        return PageResponse.of(items, request, total);
    }

    public WorkflowDetail workflow(long id) {
        StoredWorkflow workflow = requireWorkflowRead(id);
        return new WorkflowDetail(workflowView(workflow), tasks(id), dependencies(id));
    }

    @Transactional
    public WorkflowView createWorkflow(WorkflowInput input) {
        CurrentUser user = AuthContext.current();
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String domainCode = domain(input.domainCode());
        requireDomainWrite(domainCode);
        if (input.connectionId() != null) {
            findConnection(input.connectionId());
        }
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement statement = connection.prepareStatement("INSERT INTO workflow(code,name,description,"
                        + "owner_id,domain_code,connection_id,schedule_cron) VALUES(?,?,?,?,?,?,?)", new String[] { "id" });
                statement.setString(1, workflowCode(input.code()));
                statement.setString(2, required(input.name(), 160, "工作流名称"));
                statement.setString(3, optional(input.description(), 2000, "工作流说明"));
                statement.setLong(4, user.id());
                statement.setString(5, domainCode);
                if (input.connectionId() == null) {
                    statement.setNull(6, java.sql.Types.BIGINT);
                }
                else {
                    statement.setLong(6, input.connectionId());
                }
                statement.setString(7, optional(input.scheduleCron(), 120, "调度表达式"));
                return statement;
            }, keys);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("工作流编码已存在");
        }
        return workflowView(requireWorkflowRead(keys.getKey().longValue()));
    }

    @Transactional
    public WorkflowView updateWorkflow(long id, WorkflowInput input) {
        StoredWorkflow existing = requireWorkflowWrite(id);
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String domainCode = input.domainCode() == null ? existing.domainCode() : domain(input.domainCode());
        requireDomainWrite(domainCode);
        Long connectionId = input.connectionId();
        if (connectionId != null) {
            findConnection(connectionId);
        }
        try {
            jdbc.update("UPDATE workflow SET code=?,name=?,description=?,domain_code=?,connection_id=?,schedule_cron=?,"
                    + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    input.code() == null ? existing.code() : workflowCode(input.code()),
                    required(input.name(), 160, "工作流名称"), optional(input.description(), 2000, "工作流说明"),
                    domainCode, connectionId, optional(input.scheduleCron(), 120, "调度表达式"), id);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("工作流编码已存在");
        }
        return workflowView(requireWorkflowRead(id));
    }

    @Transactional
    public void deleteWorkflow(long id) {
        requireWorkflowWrite(id);
        jdbc.update("DELETE FROM workflow_operation WHERE workflow_id=?", id);
        jdbc.update("DELETE FROM workflow_run WHERE workflow_id=?", id);
        jdbc.update("DELETE FROM workflow_dependency WHERE workflow_id=?", id);
        jdbc.update("DELETE FROM workflow_task WHERE workflow_id=?", id);
        jdbc.update("DELETE FROM workflow WHERE id=?", id);
    }

    public List<TaskView> tasks(long workflowId) {
        requireWorkflowRead(workflowId);
        return jdbc.query("SELECT id,workflow_id,task_key,name,task_type,definition_json,owner_id,status,created_at,"
                + "updated_at FROM workflow_task WHERE workflow_id=? ORDER BY id", this::taskRow, workflowId);
    }

    @Transactional
    public TaskView createTask(long workflowId, TaskInput input) {
        requireWorkflowWrite(workflowId);
        CurrentUser user = AuthContext.current();
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String taskType = taskType(input.taskType());
        String definition = definition(input.definitionJson());
        lineageParser.validate(taskType, definition);
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement statement = connection.prepareStatement("INSERT INTO workflow_task(workflow_id,task_key,"
                        + "name,task_type,definition_json,owner_id) VALUES(?,?,?,?,?,?)", new String[] { "id" });
                statement.setLong(1, workflowId);
                statement.setString(2, taskKey(input.taskKey()));
                statement.setString(3, required(input.name(), 200, "任务名称"));
                statement.setString(4, taskType);
                statement.setString(5, definition);
                statement.setLong(6, user.id());
                return statement;
            }, keys);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("同一工作流中的 taskKey 不能重复");
        }
        jdbc.update("UPDATE workflow SET status='DRAFT',enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?", workflowId);
        return task(keys.getKey().longValue());
    }

    public TaskView task(long id) {
        StoredTask task = findTask(id);
        requireWorkflowRead(task.workflowId());
        return taskView(task);
    }

    @Transactional
    public TaskView updateTask(long id, TaskInput input) {
        StoredTask existing = findTask(id);
        requireWorkflowWrite(existing.workflowId());
        if (input == null) {
            throw ApiException.badRequest("请求体不能为空");
        }
        String taskType = input.taskType() == null ? existing.taskType() : taskType(input.taskType());
        String definition = input.definitionJson() == null ? existing.definitionJson() : definition(input.definitionJson());
        lineageParser.validate(taskType, definition);
        try {
            jdbc.update("UPDATE workflow_task SET task_key=?,name=?,task_type=?,definition_json=?,status='DRAFT',"
                    + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    input.taskKey() == null ? existing.taskKey() : taskKey(input.taskKey()),
                    required(input.name(), 200, "任务名称"), taskType, definition, id);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("同一工作流中的 taskKey 不能重复");
        }
        jdbc.update("UPDATE workflow SET status='DRAFT',enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                existing.workflowId());
        return task(id);
    }

    @Transactional
    public void deleteTask(long id) {
        StoredTask task = findTask(id);
        requireWorkflowWrite(task.workflowId());
        jdbc.update("DELETE FROM workflow_dependency WHERE upstream_task_id=? OR downstream_task_id=?", id, id);
        jdbc.update("DELETE FROM workflow_task WHERE id=?", id);
        jdbc.update("UPDATE workflow SET status='DRAFT',enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                task.workflowId());
    }

    public List<DependencyView> dependencies(long workflowId) {
        requireWorkflowRead(workflowId);
        return jdbc.query("SELECT id,workflow_id,upstream_task_id,downstream_task_id,dependency_type,created_at "
                + "FROM workflow_dependency WHERE workflow_id=? ORDER BY id", this::dependencyRow, workflowId);
    }

    @Transactional
    public DependencyView createDependency(long workflowId, DependencyInput input) {
        requireWorkflowWrite(workflowId);
        if (input == null || input.upstreamTaskId() == null || input.downstreamTaskId() == null) {
            throw ApiException.badRequest("上下游任务 ID 不能为空");
        }
        StoredTask upstream = findTask(input.upstreamTaskId());
        StoredTask downstream = findTask(input.downstreamTaskId());
        if (upstream.workflowId() != workflowId || downstream.workflowId() != workflowId) {
            throw ApiException.badRequest("依赖的上下游任务必须属于同一工作流");
        }
        String type = input.dependencyType() == null ? "SUCCESS" : input.dependencyType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("SUCCESS", "FAILURE", "ALL").contains(type)) {
            throw ApiException.badRequest("依赖类型仅支持 SUCCESS、FAILURE、ALL");
        }
        List<WorkflowGraph.Edge> candidate = new ArrayList<>(graphEdges(workflowId));
        candidate.add(new WorkflowGraph.Edge(upstream.id(), downstream.id()));
        WorkflowGraph.validate(taskIds(workflowId), candidate);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("INSERT INTO workflow_dependency(workflow_id,"
                    + "upstream_task_id,downstream_task_id,dependency_type) VALUES(?,?,?,?)", new String[] { "id" });
            statement.setLong(1, workflowId);
            statement.setLong(2, upstream.id());
            statement.setLong(3, downstream.id());
            statement.setString(4, type);
            return statement;
        }, keys);
        jdbc.update("UPDATE workflow SET status='DRAFT',enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?", workflowId);
        return jdbc.queryForObject("SELECT id,workflow_id,upstream_task_id,downstream_task_id,dependency_type,created_at "
                + "FROM workflow_dependency WHERE id=?", this::dependencyRow, keys.getKey().longValue());
    }

    @Transactional
    public void deleteDependency(long id) {
        DependencyView dependency = jdbc.query("SELECT id,workflow_id,upstream_task_id,downstream_task_id,dependency_type,"
                + "created_at FROM workflow_dependency WHERE id=?", this::dependencyRow, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("依赖不存在"));
        requireWorkflowWrite(dependency.workflowId());
        jdbc.update("DELETE FROM workflow_dependency WHERE id=?", id);
        jdbc.update("UPDATE workflow SET status='DRAFT',enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                dependency.workflowId());
    }

    public LineageView lineage(long workflowId) {
        requireWorkflowRead(workflowId);
        List<TaskView> tasks = tasks(workflowId);
        List<LineageTaskView> taskLineage = new ArrayList<>();
        Set<String> tables = new LinkedHashSet<>();
        List<LineageEdgeView> edges = new ArrayList<>();
        for (TaskView task : tasks) {
            TaskLineageParser.TaskLineage parsed = lineageParser.parse(task.id(), task.taskKey(), task.taskType(),
                    task.definitionJson());
            taskLineage.add(new LineageTaskView(task.id(), task.taskKey(), parsed.sourceTables(), parsed.risks(),
                    parsed.queryGuardAccepted()));
            tables.addAll(parsed.sourceTables());
            for (String table : parsed.sourceTables()) {
                edges.add(new LineageEdgeView("table:" + table, "task:" + task.taskKey(), "INPUT"));
            }
        }
        Map<Long, String> keys = new HashMap<>();
        tasks.forEach(task -> keys.put(task.id(), task.taskKey()));
        for (DependencyView dependency : dependencies(workflowId)) {
            edges.add(new LineageEdgeView("task:" + keys.get(dependency.upstreamTaskId()),
                    "task:" + keys.get(dependency.downstreamTaskId()), "DEPENDENCY"));
        }
        return new LineageView(workflowId, List.copyOf(tables), taskLineage, edges, false);
    }

    @Transactional
    public OperationResult lifecycle(long workflowId, String rawOperation, Boolean requestedDryRun) {
        StoredWorkflow workflow = requireWorkflowWrite(workflowId);
        String operation = rawOperation.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PUBLISH", "ENABLE", "DISABLE", "OFFLINE").contains(operation)) {
            throw ApiException.badRequest("不支持的生命周期操作");
        }
        if ("PUBLISH".equals(operation)) {
            WorkflowGraph.validate(taskIds(workflowId), graphEdges(workflowId));
            if (taskIds(workflowId).isEmpty()) {
                throw ApiException.badRequest("至少添加一个任务后才能发布");
            }
        }
        if ("ENABLE".equals(operation) && ("DRAFT".equals(workflow.status()) || "OFFLINE".equals(workflow.status()))) {
            throw ApiException.badRequest("工作流须先发布且未下线才能启用");
        }
        boolean realRequested = Boolean.FALSE.equals(requestedDryRun);
        RemoteDecision remote = remoteDecision(workflow, realRequested);
        if (remote.unsupported()) {
            return auditOperation(workflowId, null, operation, null, UNSUPPORTED_REMOTE_OPERATION, true, null,
                    "DolphinScheduler 当前不支持真实远端变更，本地状态未修改", List.of());
        }
        String remoteReference = null;
        boolean real = realRequested && remote.realPossible() && !"PUBLISH".equals(operation);
        if (real) {
            try {
                OrchestrationConnectorClient.ConnectorConnection connection = remoteConnection(remote.connection());
                OrchestrationConnectorClient.RemoteMutation response = connector.setAirflowPaused(connection, workflow.code(),
                        !"ENABLE".equals(operation));
                remoteReference = response.remoteReference();
            }
            catch (RuntimeException exception) {
                return auditOperation(workflowId, null, operation, null, "FAILED", false, null,
                        safeConnectorError(exception) + "；本地状态未修改", List.of());
            }
        }
        boolean dryRun = !real;
        switch (operation) {
            case "PUBLISH" -> {
                jdbc.update("UPDATE workflow SET status='PUBLISHED',updated_at=CURRENT_TIMESTAMP WHERE id=?", workflowId);
                jdbc.update("UPDATE workflow_task SET status='PUBLISHED',updated_at=CURRENT_TIMESTAMP WHERE workflow_id=?",
                        workflowId);
            }
            case "ENABLE" -> jdbc.update("UPDATE workflow SET enabled=TRUE,status='PUBLISHED',updated_at=CURRENT_TIMESTAMP "
                    + "WHERE id=?", workflowId);
            case "DISABLE" -> jdbc.update("UPDATE workflow SET enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    workflowId);
            case "OFFLINE" -> jdbc.update("UPDATE workflow SET enabled=FALSE,status='OFFLINE',updated_at=CURRENT_TIMESTAMP "
                    + "WHERE id=?", workflowId);
            default -> throw ApiException.badRequest("不支持的生命周期操作");
        }
        String detail = real ? "Airflow API v1 真实变更已接受；本地状态已更新"
                : "仅更新本地生命周期状态；" + remote.reason() + "；未改变远端状态";
        return auditOperation(workflowId, null, operation, null, dryRun ? "DRY_RUN" : "SUCCESS", dryRun,
                remoteReference, detail, List.of());
    }

    @Transactional
    public OperationResult retryWorkflow(long workflowId, Boolean requestedDryRun) {
        StoredWorkflow workflow = requireWorkflowWrite(workflowId);
        boolean realRequested = Boolean.FALSE.equals(requestedDryRun);
        RemoteDecision remote = remoteDecision(workflow, realRequested);
        if (remote.unsupported()) {
            return auditOperation(workflowId, null, "RETRY", null, UNSUPPORTED_REMOTE_OPERATION, true, null,
                    "DolphinScheduler 当前不支持真实远端重试，旧运行保持不变", List.of());
        }
        String runId = UUID.randomUUID().toString();
        boolean real = realRequested && remote.realPossible();
        String remoteReference = null;
        String failure = null;
        if (real) {
            try {
                remoteReference = connector.triggerAirflowDagRun(remoteConnection(remote.connection()), workflow.code())
                        .remoteReference();
            }
            catch (RuntimeException exception) {
                failure = safeConnectorError(exception);
                real = false;
            }
        }
        boolean dryRun = failure == null && !real;
        insertRun(workflowId, runId, "RETRY", failure != null ? "FAILED" : real ? "QUEUED" : "DRY_RUN",
                failure == null ? null : failure,
                evidence(isDemo(workflow), remoteReference != null, List.of(), remote.reason()));
        if (failure == null && real) {
            dryRun = false;
        }
        return auditOperation(workflowId, runId, "RETRY", null, failure != null ? "FAILED" : dryRun ? "DRY_RUN" : "SUCCESS",
                dryRun, remoteReference, failure != null ? failure : dryRun
                        ? "已新增本地 dryRun 运行，旧运行保留；" + remote.reason() + "；未改变远端状态"
                        : "Airflow API v1 已接受新运行，旧运行保留",
                List.of());
    }

    @Transactional
    public OperationResult retryDownstream(long taskId, String sourceRunId, Boolean requestedDryRun) {
        StoredTask selected = findTask(taskId);
        StoredWorkflow workflow = requireWorkflowWrite(selected.workflowId());
        List<Long> affectedIds = WorkflowGraph.retrySet(taskId, taskIds(workflow.id()), graphEdges(workflow.id()));
        Map<Long, TaskView> tasksById = new HashMap<>();
        tasks(workflow.id()).forEach(task -> tasksById.put(task.id(), task));
        List<AffectedTask> affected = affectedIds.stream().map(tasksById::get).map(task -> new AffectedTask(task.id(),
                task.taskKey(), task.name())).toList();
        boolean realRequested = Boolean.FALSE.equals(requestedDryRun);
        RemoteDecision remote = remoteDecision(workflow, realRequested);
        if (remote.unsupported()) {
            return auditOperation(workflow.id(), sourceRunId, "RETRY_DOWNSTREAM", taskId, UNSUPPORTED_REMOTE_OPERATION,
                    true, null, "DolphinScheduler 当前不支持真实远端重试，旧运行保持不变", affected);
        }
        boolean canRunRemotely = realRequested && remote.realPossible() && sourceRunId != null && !sourceRunId.isBlank();
        String reason = remote.reason();
        if (realRequested && remote.realPossible() && !canRunRemotely) {
            reason = "缺少源 Airflow dagRunId，已强制 dryRun";
        }
        String runId = UUID.randomUUID().toString();
        String remoteReference = null;
        String failure = null;
        boolean real = canRunRemotely;
        if (real) {
            try {
                remoteReference = connector.clearAirflowTasks(remoteConnection(remote.connection()), workflow.code(), sourceRunId,
                        affected.stream().map(AffectedTask::taskKey).toList()).remoteReference();
            }
            catch (RuntimeException exception) {
                failure = safeConnectorError(exception);
                real = false;
            }
        }
        boolean dryRun = failure == null && !real;
        insertRun(workflow.id(), runId, "RETRY_DOWNSTREAM", failure != null ? "FAILED" : real ? "QUEUED" : "DRY_RUN",
                failure == null ? null : failure,
                evidence(isDemo(workflow), remoteReference != null, affectedIds, reason + ";sourceRunId=" + sourceRunId));
        return auditOperation(workflow.id(), runId, "RETRY_DOWNSTREAM", taskId,
                failure != null ? "FAILED" : dryRun ? "DRY_RUN" : "SUCCESS", dryRun, remoteReference,
                failure != null ? failure : dryRun ? "按真实 DAG 拓扑计算选中任务及全部下游；旧运行保留；" + reason
                        : "Airflow API v1 已接受选中任务及全部下游重试；旧运行保留",
                affected);
    }

    public PageResponse<RunView> runs(long workflowId, PageRequest request) {
        requireWorkflowRead(workflowId);
        long total = count("SELECT COUNT(*) FROM workflow_run WHERE workflow_id=?", List.of(workflowId));
        List<RunView> items = request.offset() >= total ? List.of()
                : jdbc.query("SELECT id,workflow_id,trigger_type,trigger_user_id,status,started_at,finished_at,evidence_json,"
                        + "error_message FROM workflow_run WHERE workflow_id=? ORDER BY started_at DESC,id DESC LIMIT ? OFFSET ?",
                        this::runRow, workflowId, request.size(), request.offset());
        return PageResponse.of(items, request, total);
    }

    public PageResponse<OperationView> operations(long workflowId, PageRequest request) {
        requireWorkflowRead(workflowId);
        long total = count("SELECT COUNT(*) FROM workflow_operation WHERE workflow_id=?", List.of(workflowId));
        List<OperationView> items = request.offset() >= total ? List.of()
                : jdbc.query("SELECT id,workflow_id,run_id,operation_type,target_task_id,status,dry_run,operator_id,"
                        + "remote_reference,detail,created_at FROM workflow_operation WHERE workflow_id=? ORDER BY id DESC "
                        + "LIMIT ? OFFSET ?", this::operationRow, workflowId, request.size(), request.offset());
        return PageResponse.of(items, request, total);
    }

    /** Review-only deterministic plan; no workflow/task/status writes and no remote calls. */
    public PlanView plan(long workflowId, String objective) {
        StoredWorkflow workflow = requireWorkflowRead(workflowId);
        List<TaskView> tasks = tasks(workflowId);
        List<DependencyView> dependencies = dependencies(workflowId);
        List<PlannedDependency> plannedDependencies = dependencies.stream().map(dependency -> new PlannedDependency(
                taskKey(tasks, dependency.upstreamTaskId()), taskKey(tasks, dependency.downstreamTaskId()),
                dependency.dependencyType())).toList();
        List<PlanStage> stages;
        if (tasks.isEmpty()) {
            stages = List.of(
                    new PlanStage(1, "EXTRACT", "抽取与元数据检查",
                            List.of(new PlannedTask(null, "extract_source", "抽取源数据", "SQL"))),
                    new PlanStage(2, "VALIDATE", "质量与权限复核",
                            List.of(new PlannedTask(null, "validate_output", "验证输出", "SQL"))),
                    new PlanStage(3, "PUBLISH_REVIEW", "人工发布审核",
                            List.of(new PlannedTask(null, "review_publish", "人工审核后发布", "MANUAL"))));
            plannedDependencies = List.of(new PlannedDependency("extract_source", "validate_output", "SUCCESS"),
                    new PlannedDependency("validate_output", "review_publish", "SUCCESS"));
        }
        else {
            Map<Long, Integer> levels = new HashMap<>();
            Map<Long, List<Long>> upstream = new HashMap<>();
            tasks.forEach(task -> upstream.put(task.id(), new ArrayList<>()));
            dependencies.forEach(dependency -> upstream.get(dependency.downstreamTaskId()).add(dependency.upstreamTaskId()));
            for (long taskId : WorkflowGraph.topologicalOrder(taskIds(workflowId), graphEdges(workflowId))) {
                int level = upstream.get(taskId).stream().map(id -> levels.getOrDefault(id, 0)).max(Integer::compareTo)
                        .orElse(-1) + 1;
                levels.put(taskId, level);
            }
            Map<Integer, List<PlannedTask>> grouped = new LinkedHashMap<>();
            tasks.stream().sorted(Comparator.comparing(task -> levels.get(task.id()))).forEach(task -> grouped
                    .computeIfAbsent(levels.get(task.id()), ignored -> new ArrayList<>()).add(new PlannedTask(task.id(),
                            task.taskKey(), task.name(), task.taskType())));
            stages = grouped.entrySet().stream().map(entry -> new PlanStage(entry.getKey() + 1,
                    "STAGE_" + (entry.getKey() + 1), "拓扑阶段 " + (entry.getKey() + 1), entry.getValue())).toList();
        }
        List<String> assumptions = new ArrayList<>(List.of("计划仅供人工审核，不会自动保存或发布",
                "SQL 血缘仅来自 QueryGuard 接受的只读 SQL，未执行任务 SQL",
                "远端权限、资源容量、调度窗口和失败重试策略仍需管理员确认"));
        if (objective != null && !objective.isBlank()) {
            assumptions.add("规划目标：" + objective.trim());
        }
        return new PlanView(workflow.id(), "REVIEW_REQUIRED", true, false, stages, plannedDependencies, assumptions);
    }

    public ApiException unsupportedRemoteOperation() {
        return new ApiException(HttpStatus.NOT_IMPLEMENTED, UNSUPPORTED_REMOTE_OPERATION,
                "DolphinScheduler 当前不支持真实远端变更");
    }

    private long upsertRemoteWorkflow(StoredConnection connection, OrchestrationConnectorClient.RemoteWorkflow remote,
            long ownerId) {
        String code = workflowCode(remote.remoteId());
        List<StoredWorkflow> existing = jdbc.query(WORKFLOW_SELECT + "WHERE code=?", this::storedWorkflowRow, code);
        if (!existing.isEmpty()) {
            StoredWorkflow workflow = existing.get(0);
            if (workflow.connectionId() != null && workflow.connectionId() != connection.id()
                    || workflow.connectionId() == null && workflow.ownerId() != ownerId) {
                throw ApiException.badRequest("远端工作流编码已被另一个连接使用: " + code);
            }
            jdbc.update("UPDATE workflow SET name=?,description=?,connection_id=?,schedule_cron=?,updated_at=CURRENT_TIMESTAMP "
                    + "WHERE id=?", required(remote.name(), 160, "远端工作流名称"),
                    optional(remote.description(), 2000, "远端工作流说明"), connection.id(),
                    optional(remote.scheduleCron(), 120, "远端调度表达式"), workflow.id());
            return workflow.id();
        }
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(update -> {
            PreparedStatement statement = update.prepareStatement("INSERT INTO workflow(code,name,description,owner_id,"
                    + "domain_code,connection_id,status,enabled,schedule_cron) VALUES(?,?,?,?,'GLOBAL',?,'PUBLISHED',?,?)",
                    new String[] { "id" });
            statement.setString(1, code);
            statement.setString(2, required(remote.name(), 160, "远端工作流名称"));
            statement.setString(3, optional(remote.description(), 2000, "远端工作流说明"));
            statement.setLong(4, ownerId);
            statement.setLong(5, connection.id());
            statement.setBoolean(6, !remote.paused());
            statement.setString(7, optional(remote.scheduleCron(), 120, "远端调度表达式"));
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    private int upsertRemoteTasks(long workflowId, OrchestrationConnectorClient.RemoteWorkflow remote, long ownerId) {
        int inserted = 0;
        Map<String, Long> taskIds = new HashMap<>();
        for (OrchestrationConnectorClient.RemoteTask task : remote.tasks()) {
            String key = taskKey(task.taskKey());
            List<Long> existing = jdbc.queryForList("SELECT id FROM workflow_task WHERE workflow_id=? AND task_key=?",
                    Long.class, workflowId, key);
            long id;
            if (existing.isEmpty()) {
                KeyHolder keys = new GeneratedKeyHolder();
                jdbc.update(connection -> {
                    PreparedStatement statement = connection.prepareStatement("INSERT INTO workflow_task(workflow_id,task_key,"
                            + "name,task_type,definition_json,owner_id,status) VALUES(?,?,?,?,?,?,'PUBLISHED')",
                            new String[] { "id" });
                    statement.setLong(1, workflowId);
                    statement.setString(2, key);
                    statement.setString(3, required(task.name(), 200, "远端任务名称"));
                    statement.setString(4, remoteTaskType(task.taskType()));
                    statement.setString(5, task.definitionJson());
                    statement.setLong(6, ownerId);
                    return statement;
                }, keys);
                id = keys.getKey().longValue();
                inserted++;
            }
            else {
                id = existing.get(0);
            }
            taskIds.put(key, id);
        }
        for (OrchestrationConnectorClient.RemoteTask task : remote.tasks()) {
            Long upstream = taskIds.get(taskKey(task.taskKey()));
            for (String rawDownstream : task.downstreamTaskIds()) {
                Long downstream = taskIds.get(taskKey(rawDownstream));
                if (downstream == null) {
                    throw ApiException.badRequest("Airflow 响应包含未知 downstream_task_id");
                }
                Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM workflow_dependency WHERE workflow_id=? "
                        + "AND upstream_task_id=? AND downstream_task_id=?", Integer.class, workflowId, upstream, downstream);
                if (count != null && count == 0) {
                    jdbc.update("INSERT INTO workflow_dependency(workflow_id,upstream_task_id,downstream_task_id) VALUES(?,?,?)",
                            workflowId, upstream, downstream);
                }
            }
        }
        WorkflowGraph.validate(taskIds(workflowId), graphEdges(workflowId));
        return inserted;
    }

    private RemoteDecision remoteDecision(StoredWorkflow workflow, boolean realRequested) {
        if (!realRequested) {
            return new RemoteDecision(null, false, false, "请求 dryRun=true");
        }
        if (workflow.connectionId() == null) {
            return new RemoteDecision(null, false, false, "未配置调度器连接，已强制 dryRun");
        }
        StoredConnection connection = findConnection(workflow.connectionId());
        if (isDemo(connection)) {
            return new RemoteDecision(connection, false, false, "[DEMO] 已强制 dryRun");
        }
        if (!configured(connection) || !connection.enabled()) {
            return new RemoteDecision(connection, false, false, "连接未完整配置或已停用，已强制 dryRun");
        }
        if ("DOLPHIN_SCHEDULER".equals(connection.tool()) && remoteMutationsEnabled) {
            return new RemoteDecision(connection, false, true, "DolphinScheduler 不支持真实远端变更");
        }
        if (!remoteMutationsEnabled) {
            return new RemoteDecision(connection, false, false, "服务端未启用远端变更，已强制 dryRun");
        }
        return new RemoteDecision(connection, true, false, "已配置 Airflow API v1 真实变更");
    }

    private OperationResult auditOperation(long workflowId, String runId, String operation, Long targetTaskId, String status,
            boolean dryRun, String remoteReference, String detail, List<AffectedTask> affected) {
        CurrentUser user = AuthContext.current();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("INSERT INTO workflow_operation(workflow_id,run_id,"
                    + "operation_type,target_task_id,status,dry_run,operator_id,remote_reference,detail) "
                    + "VALUES(?,?,?,?,?,?,?,?,?)", new String[] { "id" });
            statement.setLong(1, workflowId);
            statement.setString(2, runId);
            statement.setString(3, operation);
            if (targetTaskId == null) {
                statement.setNull(4, java.sql.Types.BIGINT);
            }
            else {
                statement.setLong(4, targetTaskId);
            }
            statement.setString(5, status);
            statement.setBoolean(6, dryRun);
            statement.setLong(7, user.id());
            statement.setString(8, optional(remoteReference, 500, "远端引用"));
            statement.setString(9, optional(detail, 2000, "操作详情"));
            return statement;
        }, keys);
        long id = keys.getKey().longValue();
        OperationView operationView = jdbc.queryForObject("SELECT id,workflow_id,run_id,operation_type,target_task_id,status,"
                + "dry_run,operator_id,remote_reference,detail,created_at FROM workflow_operation WHERE id=?",
                this::operationRow, id);
        return new OperationResult(operationView, affected, remoteReference != null && !dryRun);
    }

    private void insertRun(long workflowId, String runId, String triggerType, String status, String error, String evidence) {
        jdbc.update("INSERT INTO workflow_run(id,workflow_id,trigger_type,trigger_user_id,status,finished_at,evidence_json,"
                + "error_message) VALUES(?,?,?,?,?,CASE WHEN ? IN ('DRY_RUN','FAILED','SUCCESS') THEN CURRENT_TIMESTAMP "
                + "ELSE NULL END,?,?)", runId, workflowId, triggerType, AuthContext.current().id(), status, status, evidence,
                optional(error, 1000, "运行错误"));
    }

    private String evidence(boolean demo, boolean remoteChanged, List<Long> affected, String reason) {
        try {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("demo", demo);
            evidence.put("remoteChanged", remoteChanged);
            evidence.put("affectedTaskIds", affected);
            evidence.put("detail", reason == null ? "" : reason.replaceAll("(?i)(password|token|secret)=[^;\\s]+", "$1=***"));
            return objectMapper.writeValueAsString(evidence);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法记录运行证据", exception);
        }
    }

    private ConnectionTestResult persistConnectionTest(StoredConnection connection, String status, boolean dryRun,
            String message, String version) {
        jdbc.update("UPDATE orchestration_connection SET status=?,last_message=?,last_tested_at=CURRENT_TIMESTAMP,"
                + "updated_at=CURRENT_TIMESTAMP WHERE id=?", status, message, connection.id());
        return new ConnectionTestResult(connection.id(), status, dryRun, message, version, LocalDateTime.now());
    }

    private OrchestrationConnectorClient.ConnectorConnection remoteConnection(StoredConnection connection) {
        return new OrchestrationConnectorClient.ConnectorConnection(connection.tool(), connection.baseUrl(),
                connection.authType(), connection.username(), cipher.decrypt(connection.secret()));
    }

    private boolean configured(StoredConnection connection) {
        return !connection.baseUrl().isBlank() && connection.secret() != null && !connection.secret().isBlank()
                && (!"BASIC".equals(connection.authType()) || connection.username() != null && !connection.username().isBlank());
    }

    private static boolean isDemo(StoredConnection connection) {
        return demo(connection.name(), connection.baseUrl());
    }

    private boolean isDemo(StoredWorkflow workflow) {
        return workflow.connectionId() != null && isDemo(findConnection(workflow.connectionId()));
    }

    private static boolean demo(String name, String baseUrl) {
        if (name != null && name.toUpperCase(Locale.ROOT).contains("[DEMO]")) {
            return true;
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            String host = URI.create(baseUrl).getHost();
            return host != null && host.toLowerCase(Locale.ROOT).endsWith(".invalid");
        }
        catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String safeConnectorError(RuntimeException exception) {
        if (exception instanceof OrchestrationConnectorClient.ConnectorException connectorException) {
            return connectorException.getMessage();
        }
        return "调度器连接或凭据不可用，请检查配置后重试";
    }

    private StoredWorkflow requireWorkflowRead(long id) {
        StoredWorkflow workflow = findWorkflow(id);
        CurrentUser user = AuthContext.current();
        if (!user.isAdmin() && !user.id().equals(workflow.ownerId())) {
            domains.requireDomainRead(workflow.domainCode());
        }
        return workflow;
    }

    private StoredWorkflow requireWorkflowWrite(long id) {
        StoredWorkflow workflow = findWorkflow(id);
        CurrentUser user = AuthContext.current();
        if (!user.isAdmin() && !user.id().equals(workflow.ownerId())) {
            domains.requireDomainWrite(workflow.domainCode());
        }
        else if (!user.isAdmin()) {
            requireDomainWrite(workflow.domainCode());
        }
        return workflow;
    }

    private void requireDomainWrite(String domainCode) {
        if (!"GLOBAL".equals(domainCode)) {
            domains.requireDomainWrite(domainCode);
        }
        else {
            domains.requireDomainRead(domainCode);
        }
    }

    private StoredConnection findConnection(long id) {
        return jdbc.query(CONNECTION_SELECT + "WHERE id=?", this::storedConnectionRow, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("调度器连接不存在"));
    }

    private StoredWorkflow findWorkflow(long id) {
        return jdbc.query(WORKFLOW_SELECT + "WHERE id=?", this::storedWorkflowRow, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("工作流不存在"));
    }

    private StoredTask findTask(long id) {
        return jdbc.query("SELECT id,workflow_id,task_key,name,task_type,definition_json,owner_id,status,created_at,updated_at "
                + "FROM workflow_task WHERE id=?", this::storedTaskRow, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("任务不存在"));
    }

    private List<Long> taskIds(long workflowId) {
        return jdbc.queryForList("SELECT id FROM workflow_task WHERE workflow_id=? ORDER BY id", Long.class, workflowId);
    }

    private List<WorkflowGraph.Edge> graphEdges(long workflowId) {
        return jdbc.query("SELECT upstream_task_id,downstream_task_id FROM workflow_dependency WHERE workflow_id=?",
                (result, row) -> new WorkflowGraph.Edge(result.getLong(1), result.getLong(2)), workflowId);
    }

    private static String taskKey(List<TaskView> tasks, long id) {
        return tasks.stream().filter(task -> task.id() == id).findFirst().map(TaskView::taskKey)
                .orElseThrow(() -> ApiException.badRequest("依赖引用了不存在的任务"));
    }

    private long count(String sql) {
        return count(sql, List.of());
    }

    private long count(String sql, List<Object> arguments) {
        Long total = jdbc.queryForObject(sql, Long.class, arguments.toArray());
        return total == null ? 0 : total;
    }

    private static Object[] appendPage(List<Object> arguments, PageRequest request) {
        List<Object> values = new ArrayList<>(arguments);
        values.add(request.size());
        values.add(request.offset());
        return values.toArray();
    }

    private ConnectionView connectionRow(ResultSet result, int row) throws SQLException {
        return connectionView(storedConnectionRow(result, row));
    }

    private StoredConnection storedConnectionRow(ResultSet result, int row) throws SQLException {
        return new StoredConnection(result.getLong("id"), result.getString("name"), result.getString("tool"),
                result.getString("base_url"), result.getString("username") == null ? "BEARER" : "BASIC",
                result.getString("username"), result.getString("secret_secret"), result.getBoolean("enabled"),
                result.getString("status"), result.getString("last_message"), time(result, "last_tested_at"),
                time(result, "created_at"), time(result, "updated_at"));
    }

    private ConnectionView connectionView(StoredConnection connection) {
        return new ConnectionView(connection.id(), connection.name(), connection.tool(), connection.baseUrl(),
                connection.authType(), connection.username(), connection.secret() != null && !connection.secret().isBlank(),
                connection.enabled(), connection.status(), connection.lastMessage(), connection.lastTestedAt(),
                isDemo(connection) || !configured(connection), connection.createdAt(), connection.updatedAt());
    }

    private WorkflowView workflowRow(ResultSet result, int row) throws SQLException {
        return workflowView(storedWorkflowRow(result, row));
    }

    private StoredWorkflow storedWorkflowRow(ResultSet result, int row) throws SQLException {
        return new StoredWorkflow(result.getLong("id"), result.getString("code"), result.getString("name"),
                result.getString("description"), result.getLong("owner_id"), result.getString("domain_code"),
                (Long) result.getObject("connection_id"), result.getString("status"), result.getBoolean("enabled"),
                result.getString("schedule_cron"), time(result, "created_at"), time(result, "updated_at"));
    }

    private static WorkflowView workflowView(StoredWorkflow workflow) {
        return new WorkflowView(workflow.id(), workflow.code(), workflow.name(), workflow.description(), workflow.ownerId(),
                workflow.domainCode(), workflow.connectionId(), workflow.status(), workflow.enabled(), workflow.scheduleCron(),
                workflow.createdAt(), workflow.updatedAt());
    }

    private TaskView taskRow(ResultSet result, int row) throws SQLException {
        return taskView(storedTaskRow(result, row));
    }

    private StoredTask storedTaskRow(ResultSet result, int row) throws SQLException {
        return new StoredTask(result.getLong("id"), result.getLong("workflow_id"), result.getString("task_key"),
                result.getString("name"), result.getString("task_type"), result.getString("definition_json"),
                result.getLong("owner_id"), result.getString("status"), time(result, "created_at"),
                time(result, "updated_at"));
    }

    private static TaskView taskView(StoredTask task) {
        return new TaskView(task.id(), task.workflowId(), task.taskKey(), task.name(), task.taskType(), task.definitionJson(),
                task.ownerId(), task.status(), task.createdAt(), task.updatedAt());
    }

    private DependencyView dependencyRow(ResultSet result, int row) throws SQLException {
        return new DependencyView(result.getLong("id"), result.getLong("workflow_id"), result.getLong("upstream_task_id"),
                result.getLong("downstream_task_id"), result.getString("dependency_type"), time(result, "created_at"));
    }

    private RunView runRow(ResultSet result, int row) throws SQLException {
        return new RunView(result.getString("id"), result.getLong("workflow_id"), result.getString("trigger_type"),
                (Long) result.getObject("trigger_user_id"), result.getString("status"), time(result, "started_at"),
                time(result, "finished_at"), result.getString("evidence_json"), result.getString("error_message"));
    }

    private OperationView operationRow(ResultSet result, int row) throws SQLException {
        return new OperationView(result.getLong("id"), result.getLong("workflow_id"), result.getString("run_id"),
                result.getString("operation_type"), (Long) result.getObject("target_task_id"), result.getString("status"),
                result.getBoolean("dry_run"), result.getLong("operator_id"), result.getString("remote_reference"),
                result.getString("detail"), time(result, "created_at"));
    }

    private static LocalDateTime time(ResultSet result, String column) throws SQLException {
        Timestamp timestamp = result.getTimestamp(column);
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private static String required(String value, int max, String label) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw ApiException.badRequest(label + "不能为空且最多 " + max + " 字符");
        }
        return value.trim();
    }

    private static String optional(String value, int max, String label) {
        if (value != null && value.length() > max) {
            throw ApiException.badRequest(label + "最多 " + max + " 字符");
        }
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String workflowCode(String value) {
        return required(value, 80, "工作流编码").replaceAll("[^A-Za-z0-9_.-]", "-");
    }

    private static String taskKey(String value) {
        String key = required(value, 120, "任务标识");
        if (!key.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,119}")) {
            throw ApiException.badRequest("任务标识须以字母、数字或下划线开头，仅含字母、数字、点、横线、下划线");
        }
        return key;
    }

    private static String domain(String value) {
        return DomainService.domainCode(value == null || value.isBlank() ? "GLOBAL" : value);
    }

    private static String tool(String value) {
        String tool = required(value, 40, "调度器类型").toUpperCase(Locale.ROOT).replace("-", "_");
        if ("DOLPHIN".equals(tool) || "DOLPHINSCHEDULER".equals(tool)) {
            tool = "DOLPHIN_SCHEDULER";
        }
        if (!Set.of("AIRFLOW", "DOLPHIN_SCHEDULER").contains(tool)) {
            throw ApiException.badRequest("调度器类型仅支持 AIRFLOW、DOLPHIN_SCHEDULER");
        }
        return tool;
    }

    private static String authType(String value) {
        String auth = value == null || value.isBlank() ? "BEARER" : value.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("BASIC", "BEARER").contains(auth)) {
            throw ApiException.badRequest("认证类型仅支持 BASIC、BEARER");
        }
        return auth;
    }

    private static void validateCredentials(String baseUrl, String auth, String username, String secret, boolean demo,
            boolean creating) {
        if (baseUrl.isBlank() || demo) {
            return;
        }
        if ("BASIC".equals(auth) && (username == null || username.isBlank())) {
            throw ApiException.badRequest("Basic 认证必须配置用户名");
        }
        if (creating && (secret == null || secret.isBlank())) {
            throw ApiException.badRequest("真实连接必须配置密码或令牌");
        }
        if (!creating && (secret == null || secret.isBlank())) {
            throw ApiException.badRequest("真实连接凭据缺失，请重新保存");
        }
    }

    private static String taskType(String value) {
        String type = required(value, 40, "任务类型").toUpperCase(Locale.ROOT);
        if (!Set.of("SQL", "PYTHON", "SHELL", "HTTP", "REMOTE", "SPARK", "FLINK", "HIVE", "MANUAL").contains(type)) {
            throw ApiException.badRequest("不支持的任务类型");
        }
        return type;
    }

    private static String remoteTaskType(String value) {
        if (value == null) {
            return "REMOTE";
        }
        String upper = value.toUpperCase(Locale.ROOT);
        if (upper.contains("SQL") || upper.contains("HIVE")) {
            return "REMOTE";
        }
        return Set.of("PYTHON", "SHELL", "HTTP", "SPARK", "FLINK").contains(upper) ? upper : "REMOTE";
    }

    private String definition(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.length() > 100_000) {
            throw ApiException.badRequest("任务 definition 最多 100000 字符");
        }
        try {
            JsonNode definition = objectMapper.readTree(value);
            if (definition == null || !definition.isObject()) {
                throw ApiException.badRequest("任务 definition 必须是 JSON 对象");
            }
            return objectMapper.writeValueAsString(definition);
        }
        catch (JsonProcessingException exception) {
            throw ApiException.badRequest("任务 definition 必须是有效 JSON");
        }
    }

    private record StoredConnection(long id, String name, String tool, String baseUrl, String authType, String username,
            String secret, boolean enabled, String status, String lastMessage, LocalDateTime lastTestedAt,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
        @Override
        public String toString() {
            return "StoredConnection[id=" + id + ", name=" + name + ", tool=" + tool + ", secret=***]";
        }
    }

    private record StoredWorkflow(long id, String code, String name, String description, long ownerId, String domainCode,
            Long connectionId, String status, boolean enabled, String scheduleCron, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    private record StoredTask(long id, long workflowId, String taskKey, String name, String taskType,
            String definitionJson, long ownerId, String status, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    private record RemoteDecision(StoredConnection connection, boolean realPossible, boolean unsupported, String reason) {
    }

    public record ConnectionInput(String name, String tool, String baseUrl, String authType, String username, String secret,
            Boolean enabled) {
        @Override
        public String toString() {
            return "ConnectionInput[name=" + name + ", tool=" + tool + ", authType=" + authType
                    + ", username=***, secret=***]";
        }
    }

    public record ConnectionView(long id, String name, String tool, String baseUrl, String authType, String username,
            boolean secretConfigured, boolean enabled, String status, String lastMessage, LocalDateTime lastTestedAt,
            boolean dryRunOnly, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record ConnectionTestResult(long connectionId, String status, boolean dryRun, String message,
            String remoteVersion, LocalDateTime testedAt) {
    }

    public record SyncResult(long connectionId, String status, boolean dryRun, String message, int workflows,
            int tasks) {
    }

    public record WorkflowInput(String code, String name, String description, String domainCode, Long connectionId,
            String scheduleCron) {
    }

    public record WorkflowView(long id, String code, String name, String description, long ownerId, String domainCode,
            Long connectionId, String status, boolean enabled, String scheduleCron, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record WorkflowDetail(WorkflowView workflow, List<TaskView> tasks, List<DependencyView> dependencies) {
    }

    public record TaskInput(String taskKey, String name, String taskType, String definitionJson) {
    }

    public record TaskView(long id, long workflowId, String taskKey, String name, String taskType, String definitionJson,
            long ownerId, String status, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record DependencyInput(Long upstreamTaskId, Long downstreamTaskId, String dependencyType) {
    }

    public record DependencyView(long id, long workflowId, long upstreamTaskId, long downstreamTaskId,
            String dependencyType, LocalDateTime createdAt) {
    }

    public record LineageView(long workflowId, List<String> tables, List<LineageTaskView> tasks,
            List<LineageEdgeView> edges, boolean sqlExecuted) {
    }

    public record LineageTaskView(long taskId, String taskKey, List<String> sourceTables, List<String> risks,
            boolean queryGuardAccepted) {
    }

    public record LineageEdgeView(String source, String target, String type) {
    }

    public record RunView(String id, long workflowId, String triggerType, Long triggerUserId, String status,
            LocalDateTime startedAt, LocalDateTime finishedAt, String evidenceJson, String errorMessage) {
    }

    public record OperationView(long id, long workflowId, String runId, String operationType, Long targetTaskId,
            String status, boolean dryRun, long operatorId, String remoteReference, String detail,
            LocalDateTime createdAt) {
    }

    public record AffectedTask(long id, String taskKey, String name) {
    }

    public record OperationResult(OperationView operation, List<AffectedTask> affectedTasks, boolean remoteChanged) {
    }

    public record PlanView(long workflowId, String status, boolean dryRun, boolean autoPublished, List<PlanStage> stages,
            List<PlannedDependency> dependencies, List<String> assumptions) {
    }

    public record PlanStage(int stage, String code, String name, List<PlannedTask> tasks) {
    }

    public record PlannedTask(Long id, String taskKey, String name, String taskType) {
    }

    public record PlannedDependency(String upstreamTaskKey, String downstreamTaskKey, String dependencyType) {
    }
}
