/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.agent;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.ai.AiPlanner;
import com.alibaba.cloud.ai.dataagent.max.ai.PlanResult;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AgentTaskService {

    private static final int MAX_MANUAL_ATTEMPTS = 2;

    private final JdbcTemplate jdbc;

    private final AiPlanner planner;

    private final QueryExecutionService queries;

    private final ObjectMapper objectMapper;

    private final SalesDeclineAnalyzer analyzer;

    public AgentTaskService(JdbcTemplate jdbc, AiPlanner planner, QueryExecutionService queries,
            ObjectMapper objectMapper, SalesDeclineAnalyzer analyzer) {
        this.jdbc = jdbc;
        this.planner = planner;
        this.queries = queries;
        this.objectMapper = objectMapper;
        this.analyzer = analyzer;
    }

    public TaskDetail create(String question, String domainCode, Boolean humanReview) {
        CurrentUser user = AuthContext.current();
        String normalizedQuestion = question == null ? "" : question.trim();
        if (normalizedQuestion.isEmpty() || normalizedQuestion.length() > 2000) {
            throw ApiException.badRequest("问题长度必须在 1 到 2000 字符之间");
        }
        String domain = domainCode == null || domainCode.isBlank() ? "GLOBAL" : domainCode.trim();
        if (!domain.matches("[A-Za-z0-9_-]{1,80}")) {
            throw ApiException.badRequest("数据域编码只能包含字母、数字、下划线和连字符");
        }
        requireDomainAccess(domain, user);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO agent_task(id,user_id,domain_code,question,status,requires_review) "
                + "VALUES(?,?,?,?,'READY',?)", id, user.id(), domain, normalizedQuestion,
                Boolean.TRUE.equals(humanReview));
        return get(id);
    }

    public PageResponse<TaskListItem> list(Integer page, Integer size) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        String ownerFilter = user.isAdmin() ? "" : " WHERE user_id=" + user.id();
        Long totalValue = jdbc.queryForObject("SELECT COUNT(*) FROM agent_task" + ownerFilter, Long.class);
        long total = totalValue == null ? 0 : totalValue;
        List<TaskListItem> items = jdbc.query("SELECT id,user_id,domain_code,question,status,summary,confidence,"
                + "requires_review,parent_task_id,created_at,updated_at,completed_at FROM agent_task" + ownerFilter
                + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?", (rs, rowNum) -> new TaskListItem(
                        rs.getString("id"), rs.getLong("user_id"), rs.getString("domain_code"), rs.getString("question"),
                        rs.getString("status"), rs.getString("summary"), nullableDouble(rs, "confidence"),
                        rs.getBoolean("requires_review"), rs.getString("parent_task_id"), time(rs, "created_at"),
                        time(rs, "updated_at"), time(rs, "completed_at")),
                request.size(), request.offset());
        return PageResponse.of(items, request, total);
    }

    public TaskDetail get(String id) {
        CurrentUser user = AuthContext.current();
        TaskRecord task = requireOwned(id, user);
        return detail(task);
    }

    public TaskDetail execute(String id) {
        CurrentUser user = AuthContext.current();
        TaskRecord task = requireOwned(id, user);
        if ("WAITING_REVIEW".equals(task.status())) {
            transition(id, "RUNNING", "WAITING_REVIEW");
            try {
                SalesDeclineAnalyzer.PreparedPlan prepared = readPlan(task.planJson());
                return runAnalysis(task, user, prepared, currentAttempt(id));
            }
            catch (RuntimeException exception) {
                failWithoutValidationStep(task, currentAttempt(id), exception);
                return get(id);
            }
        }
        if (!"READY".equals(task.status()) && !"DRAFT".equals(task.status())) {
            throw ApiException.badRequest("只有 READY 任务可执行，WAITING_REVIEW 任务可确认，FAILED 任务请使用重试");
        }
        transition(id, "RUNNING", task.status());
        int attempt = Math.max(1, currentAttempt(id));
        SalesDeclineAnalyzer.PreparedPlan prepared;
        try {
            prepared = prepare(task, attempt);
        }
        catch (RuntimeException exception) {
            failWithoutValidationStep(task, attempt, exception);
            return get(id);
        }
        if (task.requiresReview()) {
            jdbc.update("UPDATE agent_task SET status='WAITING_REVIEW',updated_at=CURRENT_TIMESTAMP WHERE id=?", id);
            return get(id);
        }
        return runAnalysis(task, user, prepared, attempt);
    }

    public TaskDetail retry(String id) {
        CurrentUser user = AuthContext.current();
        TaskRecord task = requireOwned(id, user);
        if (!"FAILED".equals(task.status())) {
            throw ApiException.badRequest("只有 FAILED 任务可以重试");
        }
        int previousAttempt = currentAttempt(id);
        if (previousAttempt >= MAX_MANUAL_ATTEMPTS) {
            throw ApiException.badRequest("该任务已完成一次人工重试；如需再次运行请使用回放创建新任务");
        }
        transition(id, "RUNNING", "FAILED");
        int attempt = previousAttempt + 1;
        try {
            SalesDeclineAnalyzer.PreparedPlan prepared = prepare(task, attempt);
            return runAnalysis(task, user, prepared, attempt);
        }
        catch (RuntimeException exception) {
            failWithoutValidationStep(task, attempt, exception);
            return get(id);
        }
    }

    public TaskDetail replay(String id) {
        CurrentUser user = AuthContext.current();
        TaskRecord source = requireOwned(id, user);
        requireDomainAccess(source.domainCode(), user);
        String replayId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO agent_task(id,user_id,domain_code,question,status,requires_review,parent_task_id) "
                + "VALUES(?,?,?,?,'READY',?,?)", replayId, user.id(), source.domainCode(), source.question(),
                source.requiresReview(), source.id());
        return get(replayId);
    }

    private SalesDeclineAnalyzer.PreparedPlan prepare(TaskRecord task, int attempt) {
        StepRecorder recorder = new StepRecorder(task.id(), attempt);
        long intentStarted = System.nanoTime();
        Map<String, Object> intent = new LinkedHashMap<>();
        intent.put("question", task.question());
        intent.put("domainCode", task.domainCode());
        intent.put("metric", "net_amount");
        intent.put("analysis", "CURRENT_BASELINE_COMPARISON_AND_DIMENSION_CONTRIBUTION");
        recorder.record(new StepDraft("INTENT", "识别销售下降分析意图", "COMPLETED", intent,
                Map.of("supported", true, "causalInference", false), null, null, null, elapsed(intentStarted)));

        long planStarted = System.nanoTime();
        PlanResult plannerResult;
        try {
            plannerResult = planner.plan(task.question(), null);
        }
        catch (RuntimeException exception) {
            String message = safeError(exception);
            recorder.record(new StepDraft("PLAN", "生成自主分析计划", "FAILED", intent,
                    Map.of("accepted", false, "reason", message), null, null, message, elapsed(planStarted)));
            throw exception;
        }
        if (plannerResult == null || plannerResult.confidence() <= 0.05) {
            String message = plannerResult == null ? "规划器未返回计划" : plannerResult.answer();
            recorder.record(new StepDraft("PLAN", "生成自主分析计划", "FAILED", intent,
                    Map.of("accepted", false, "reason", safeError(message)), null, null, safeError(message),
                    elapsed(planStarted)));
            throw new SalesDeclineAnalyzer.AnalysisException("PLAN_REJECTED", safeError(message));
        }
        SalesDeclineAnalyzer.PreparedPlan prepared;
        try {
            prepared = analyzer.prepare(task.question(), plannerResult);
        }
        catch (RuntimeException exception) {
            String message = safeError(exception);
            recorder.record(new StepDraft("PLAN", "生成自主分析计划", "FAILED", intent,
                    Map.of("accepted", false, "reason", message), plannerResult.sql(), null, message,
                    elapsed(planStarted)));
            throw exception;
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("planner", plannerResult);
        output.put("period", prepared.period());
        output.put("steps", prepared.steps());
        output.put("deterministicExecution", true);
        output.put("reviewRequired", task.requiresReview());
        recorder.record(new StepDraft("PLAN", "生成当前/基期、同环比与三维下钻计划", "COMPLETED", intent, output,
                plannerResult.sql(), null, null, elapsed(planStarted)));
        jdbc.update("UPDATE agent_task SET plan_json=?,confidence=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                json(prepared), plannerResult.confidence(), task.id());
        return prepared;
    }

    private TaskDetail runAnalysis(TaskRecord task, CurrentUser user, SalesDeclineAnalyzer.PreparedPlan prepared,
            int attempt) {
        try {
            SalesDeclineAnalyzer.AnalysisResult result = analyzer.analyze(task, user, prepared,
                    new StepRecorder(task.id(), attempt));
            jdbc.update("UPDATE agent_task SET status='SUCCEEDED',summary=?,confidence=?,updated_at=CURRENT_TIMESTAMP,"
                    + "completed_at=CURRENT_TIMESTAMP WHERE id=?", result.summary(), prepared.planner().confidence(),
                    task.id());
        }
        catch (RuntimeException exception) {
            String message = safeError(exception);
            StepRecorder recorder = new StepRecorder(task.id(), attempt);
            recorder.record(new StepDraft("VALIDATION", "分析验证未通过", "FAILED",
                    Map.of("taskId", task.id(), "attempt", attempt),
                    Map.of("valid", false, "error", message), null, null, message, 0));
            jdbc.update("UPDATE agent_task SET status='FAILED',summary=?,updated_at=CURRENT_TIMESTAMP,"
                    + "completed_at=CURRENT_TIMESTAMP WHERE id=?", message, task.id());
        }
        return get(task.id());
    }

    private void failWithoutValidationStep(TaskRecord task, int attempt, RuntimeException exception) {
        String message = safeError(exception);
        StepRecorder recorder = new StepRecorder(task.id(), attempt);
        if (recorder.nextSequence() == 1) {
            recorder.record(new StepDraft("VALIDATION", "任务准备失败", "FAILED", Map.of("taskId", task.id()),
                    Map.of("valid", false, "error", message), null, null, message, 0));
        }
        jdbc.update("UPDATE agent_task SET status='FAILED',summary=?,updated_at=CURRENT_TIMESTAMP,"
                + "completed_at=CURRENT_TIMESTAMP WHERE id=?", message, task.id());
    }

    private TaskRecord requireOwned(String id, CurrentUser user) {
        List<TaskRecord> found = jdbc.query("SELECT id,user_id,domain_code,question,status,plan_json,summary,confidence,"
                + "requires_review,parent_task_id,created_at,updated_at,completed_at FROM agent_task WHERE id=?",
                (rs, rowNum) -> mapTask(rs), id);
        if (found.isEmpty()) {
            throw ApiException.notFound("Agent 任务不存在");
        }
        TaskRecord task = found.get(0);
        if (!user.isAdmin() && task.userId() != user.id()) {
            throw ApiException.forbidden("无权访问其他用户的 Agent 任务");
        }
        return task;
    }

    private void requireDomainAccess(String domain, CurrentUser user) {
        if ("GLOBAL".equalsIgnoreCase(domain) || user.isAdmin()) {
            return;
        }
        List<Map<String, Object>> workspaces = jdbc.queryForList(
                "SELECT id,owner_id,enabled FROM domain_workspace WHERE code=?", domain);
        if (workspaces.isEmpty()) {
            throw ApiException.badRequest("数据域不存在");
        }
        Map<String, Object> workspace = workspaces.get(0);
        if (!Boolean.TRUE.equals(workspace.get("enabled")) && !Boolean.TRUE.equals(workspace.get("ENABLED"))) {
            throw ApiException.forbidden("数据域已停用");
        }
        Number owner = (Number) value(workspace, "owner_id", "OWNER_ID");
        if (owner != null && owner.longValue() == user.id()) {
            return;
        }
        Number domainId = (Number) value(workspace, "id", "ID");
        Long members = jdbc.queryForObject("SELECT COUNT(*) FROM domain_member WHERE domain_id=? AND user_id=?",
                Long.class, domainId, user.id());
        if (members == null || members == 0) {
            throw ApiException.forbidden("当前用户不是该数据域成员");
        }
    }

    private TaskDetail detail(TaskRecord task) {
        return new TaskDetail(task.id(), task.userId(), task.domainCode(), task.question(), task.status(),
                parseJson(task.planJson()), task.summary(), task.confidence(), task.requiresReview(), task.parentTaskId(),
                task.createdAt(), task.updatedAt(), task.completedAt(), steps(task.id()));
    }

    private List<AgentStep> steps(String taskId) {
        return jdbc.query("SELECT id,task_id,sequence_no,step_type,title,status,input_json,output_json,sql_text,"
                + "trace_id,error_message,attempts,duration_ms,created_at,finished_at FROM agent_step "
                + "WHERE task_id=? ORDER BY sequence_no,id", (rs, rowNum) -> new AgentStep(rs.getLong("id"),
                        rs.getString("task_id"), rs.getInt("sequence_no"), rs.getString("step_type"),
                        rs.getString("title"), rs.getString("status"), parseJson(rs.getString("input_json")),
                        parseJson(rs.getString("output_json")), rs.getString("sql_text"), rs.getString("trace_id"),
                        rs.getString("error_message"), rs.getInt("attempts"), rs.getLong("duration_ms"),
                        time(rs, "created_at"), time(rs, "finished_at")), taskId);
    }

    private int currentAttempt(String taskId) {
        Integer value = jdbc.queryForObject("SELECT COALESCE(MAX(attempts),0) FROM agent_step WHERE task_id=?",
                Integer.class, taskId);
        return value == null ? 0 : value;
    }

    private void transition(String id, String target, String expected) {
        int changed = jdbc.update("UPDATE agent_task SET status=?,updated_at=CURRENT_TIMESTAMP,completed_at=NULL "
                + "WHERE id=? AND status=?", target, id, expected);
        if (changed != 1) {
            throw ApiException.badRequest("任务状态已变化，请刷新后重试");
        }
    }

    private SalesDeclineAnalyzer.PreparedPlan readPlan(String value) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest("任务缺少已审核计划，请使用重试重新规划");
        }
        try {
            return objectMapper.readValue(value, SalesDeclineAnalyzer.PreparedPlan.class);
        }
        catch (JsonProcessingException exception) {
            throw ApiException.badRequest("已保存计划无法读取，请使用重试重新规划");
        }
    }

    private TaskRecord mapTask(ResultSet rs) throws SQLException {
        return new TaskRecord(rs.getString("id"), rs.getLong("user_id"), rs.getString("domain_code"),
                rs.getString("question"), rs.getString("status"), rs.getString("plan_json"), rs.getString("summary"),
                nullableDouble(rs, "confidence"), rs.getBoolean("requires_review"), rs.getString("parent_task_id"),
                time(rs, "created_at"), time(rs, "updated_at"), time(rs, "completed_at"));
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column) == null ? null : rs.getTimestamp(column).toLocalDateTime();
    }

    private Object parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(value, new TypeReference<Object>() {
            });
        }
        catch (JsonProcessingException exception) {
            return Map.of("unreadableJson", true);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("Agent 证据序列化失败", exception);
        }
    }

    private static Object value(Map<String, Object> row, String lower, String upper) {
        return row.containsKey(lower) ? row.get(lower) : row.get(upper);
    }

    private static String safeError(Throwable throwable) {
        return safeError(throwable.getMessage() == null ? throwable.getClass().getSimpleName() : throwable.getMessage());
    }

    private static String safeError(String message) {
        String safe = message == null || message.isBlank() ? "Agent 执行失败" : message.replaceAll("[\\p{Cntrl}]", " ");
        return safe.substring(0, Math.min(900, safe.length()));
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private final class StepRecorder implements SalesDeclineAnalyzer.StepSink {

        private final String taskId;

        private final int attempt;

        private int sequence;

        private StepRecorder(String taskId, int attempt) {
            this.taskId = taskId;
            this.attempt = Math.max(1, attempt);
            Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(sequence_no),0) FROM agent_step WHERE task_id=?",
                    Integer.class, taskId);
            this.sequence = max == null ? 0 : max;
        }

        private int nextSequence() {
            return sequence + 1;
        }

        @Override
        public AgentStep record(StepDraft draft) {
            int sequenceNo = ++sequence;
            String traceId = draft.traceId() == null || draft.traceId().isBlank() ? UUID.randomUUID().toString()
                    : draft.traceId();
            jdbc.update("INSERT INTO agent_step(task_id,sequence_no,step_type,title,status,input_json,output_json,"
                    + "sql_text,trace_id,error_message,attempts,duration_ms,finished_at) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)", taskId, sequenceNo, draft.stepType(),
                    draft.title(), draft.status(), json(draft.input()), json(draft.output()), draft.sql(), traceId,
                    draft.errorMessage(), attempt, Math.max(0, draft.durationMs()));
            Long id = jdbc.queryForObject("SELECT id FROM agent_step WHERE task_id=? AND sequence_no=?", Long.class,
                    taskId, sequenceNo);
            return new AgentStep(id, taskId, sequenceNo, draft.stepType(), draft.title(), draft.status(), draft.input(),
                    draft.output(), draft.sql(), traceId, draft.errorMessage(), attempt, draft.durationMs(),
                    LocalDateTime.now(), LocalDateTime.now());
        }

        @Override
        public void updateOutput(AgentStep step, Object output) {
            jdbc.update("UPDATE agent_step SET output_json=? WHERE id=? AND task_id=?", json(output), step.id(), taskId);
        }

    }

    public record TaskRecord(String id, long userId, String domainCode, String question, String status, String planJson,
            String summary, Double confidence, boolean requiresReview, String parentTaskId, LocalDateTime createdAt,
            LocalDateTime updatedAt, LocalDateTime completedAt) {
    }

    public record StepDraft(String stepType, String title, String status, Object input, Object output, String sql,
            String traceId, String errorMessage, long durationMs) {
    }

    public record AgentStep(Long id, String taskId, int sequenceNo, String stepType, String title, String status,
            Object input, Object output, String sql, String traceId, String errorMessage, int attempts, long durationMs,
            LocalDateTime createdAt, LocalDateTime finishedAt) {
    }

    public record TaskListItem(String id, long userId, String domainCode, String question, String status, String summary,
            Double confidence, boolean requiresReview, String parentTaskId, LocalDateTime createdAt,
            LocalDateTime updatedAt, LocalDateTime completedAt) {
    }

    public record TaskDetail(String id, long userId, String domainCode, String question, String status, Object plan,
            String summary, Double confidence, boolean requiresReview, String parentTaskId, LocalDateTime createdAt,
            LocalDateTime updatedAt, LocalDateTime completedAt, List<AgentStep> steps) {

        public TaskDetail {
            steps = List.copyOf(steps == null ? List.of() : steps);
        }

    }

}
