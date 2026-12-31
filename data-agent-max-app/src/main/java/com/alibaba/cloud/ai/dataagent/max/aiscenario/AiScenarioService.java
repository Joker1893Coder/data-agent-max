/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.aiscenario;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.agent.AgentTaskService;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.delivery.DeliverableService;
import com.alibaba.cloud.ai.dataagent.max.delivery.ForecastService;
import com.alibaba.cloud.ai.dataagent.max.domain.DomainService;
import com.alibaba.cloud.ai.dataagent.max.domain.RagService;
import com.alibaba.cloud.ai.dataagent.max.workspace.ChatService;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * v5 scenario facade. Routing is deliberately explicit: no scenario emulates a
 * result that belongs to another service. Every execution and golden check is
 * persisted for the current owner.
 */
@Service
public class AiScenarioService {

    public static final String EVALUATION_SCOPE = "LOCAL_GOLDEN_EXECUTION_V1：仅记录本次本地路由的实际执行结果、"
            + "耗时和确定性 golden 检查得分，不是远端模型准确率、通用质量分或商业产品等效性声明。";

    private static final String RUN_SELECT = "SELECT r.id,r.scenario_id,s.code AS scenario_code,s.name AS scenario_name,"
            + "r.user_id,r.domain_code,r.question,r.status,r.answer,r.task_id,r.trace_id,r.evidence_json,"
            + "r.created_at,r.completed_at FROM ai_scenario_run r JOIN ai_scenario s ON s.id=r.scenario_id ";

    private static final String EVALUATION_SELECT = "SELECT e.id,e.scenario_id,s.code AS scenario_code,e.user_id,"
            + "e.question,e.status,e.expected_json,e.actual_json,e.latency_ms,e.score,e.notes,e.created_at "
            + "FROM ai_evaluation e LEFT JOIN ai_scenario s ON s.id=e.scenario_id ";

    private final JdbcTemplate jdbc;

    private final ObjectMapper json;

    private final DomainService domains;

    private final AgentTaskService tasks;

    private final ChatService chat;

    private final ForecastService forecasts;

    private final RagService rag;

    private final DeliverableService deliverables;

    public AiScenarioService(JdbcTemplate jdbc, ObjectMapper json, DomainService domains, AgentTaskService tasks,
            ChatService chat, ForecastService forecasts, RagService rag, DeliverableService deliverables) {
        this.jdbc = jdbc;
        this.json = json;
        this.domains = domains;
        this.tasks = tasks;
        this.chat = chat;
        this.forecasts = forecasts;
        this.rag = rag;
        this.deliverables = deliverables;
    }

    public PageResponse<ScenarioView> list(Integer page, Integer size) {
        AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM ai_scenario WHERE enabled=TRUE", Long.class);
        long total = counted == null ? 0 : counted;
        List<ScenarioView> items = List.of();
        if (request.offset() < total) {
            items = jdbc.query("SELECT id,code,name,scenario_type,description,question_template,required_capability,"
                    + "enabled,created_at FROM ai_scenario WHERE enabled=TRUE ORDER BY id LIMIT ? OFFSET ?",
                    this::scenarioRow, request.size(), request.offset());
        }
        return PageResponse.of(items, request, total);
    }

    public CapabilityMap capabilities() {
        AuthContext.current();
        List<CapabilityView> capabilities = List.of(
                capability("ROOT_CAUSE", "AgentTaskService", "question, domainCode, humanReview",
                        "任务计划、查询步骤、贡献证据、taskId/traceId", "算术贡献和相关性不等于因果证明"),
                capability("TREND", "ChatService", "question, domainCode, modelId", "实际查询、趋势回答、traceId",
                        "趋势描述不自动证明未来变化"),
                capability("COMPARISON", "ChatService", "question, domainCode, modelId", "实际查询、对比回答、traceId",
                        "必须核对当前期、基期和指标口径"),
                capability("TOPN", "ChatService", "question, domainCode, modelId", "有界排序结果、回答、traceId",
                        "截断结果不能当作完整总体"),
                capability("FORECAST", "ForecastService", "question, taskId, months(1-6), domainCode",
                        "最近24个月实际点、统计外推、taskId/traceId", "线性统计外推不是业务承诺或因果预测"),
                capability("COMPLIANCE_RAG", "RagService", "question, domainCode, useModel, modelId",
                        "域内检索回答、citations、traceId、模型降级原因", "无引用时明确证据不足；私有域不跨域泄露"),
                capability("REPORT", "DeliverableService", "question, taskId, format(HTML/MARKDOWN/PPTX/JSON)",
                        "真实deliverable及下载地址；缺任务时返回所需步骤", "没有taskId时不伪造报告或下载地址"));
        List<ResearchView> research = List.of(
                new ResearchView("ThoughtSpot", "搜索式分析与自然语言问数"),
                new ResearchView("Power BI Copilot", "报表辅助与语义模型交互"),
                new ResearchView("Snowflake Cortex", "仓库内治理与数据智能能力"),
                new ResearchView("Databricks Genie", "湖仓数据对话与证据探索"),
                new ResearchView("Tableau", "可视化探索与指标解释"),
                new ResearchView("国内 BI 产品", "中文问数、报表与企业权限实践"));
        return new CapabilityMap(capabilities, research,
                "商业产品仅作能力研究映射；未声明已集成、功能等效或达到其准确率。", EVALUATION_SCOPE);
    }

    public RunView run(String rawCode, RunRequest request) {
        CurrentUser user = AuthContext.requireAnalyst();
        Scenario scenario = requireScenario(rawCode);
        String question = requireQuestion(request == null ? null : request.question());
        String domain = domain(request.domainCode());
        domains.requireDomainRead(domain);
        validateRouteInputs(scenario.code(), request);

        String runId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        jdbc.update("INSERT INTO ai_scenario_run(id,scenario_id,user_id,domain_code,question,status,evidence_json) "
                + "VALUES(?,?,?,?,?,'RUNNING',?)", runId, scenario.id(), user.id(), domain, question,
                writeJson(RunEvidence.empty("RUNNING")));
        try {
            Outcome outcome = switch (scenario.code()) {
                case "ROOT_CAUSE" -> rootCause(question, domain, request);
                case "TREND", "COMPARISON", "TOPN" -> ordinaryChat(question, request);
                case "FORECAST" -> forecast(question, domain, request);
                case "COMPLIANCE_RAG" -> complianceRag(question, domain, request);
                case "REPORT" -> report(question, request);
                default -> throw ApiException.badRequest("场景路由未配置");
            };
            complete(runId, outcome, elapsed(started));
        }
        catch (RuntimeException exception) {
            String error = safeError(exception);
            Outcome failed = new Outcome("FAILED", "场景执行失败，未生成分析结论。", null, null, List.of(),
                    List.of("本次运行已记录为 FAILED；错误信息不会作为成功分析答案。"), null, null, error);
            complete(runId, failed, elapsed(started));
            // Security failures remain HTTP security failures; the persisted run
            // contains no downstream answer or evidence.
            if (exception instanceof ApiException api && api.status() == HttpStatus.FORBIDDEN) {
                throw exception;
            }
        }
        return ownedRun(runId, user);
    }

    public PageResponse<RunView> runs(Integer page, Integer size, String scenarioCode, String domainCode) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> arguments = new ArrayList<>();
        if (!user.isAdmin()) {
            where.append(" AND r.user_id=?");
            arguments.add(user.id());
            where.append(" AND (r.domain_code='GLOBAL' OR EXISTS(SELECT 1 FROM domain_workspace d "
                    + "WHERE d.code=r.domain_code AND d.enabled=TRUE AND (d.owner_id=? OR EXISTS("
                    + "SELECT 1 FROM domain_member m WHERE m.domain_id=d.id AND m.user_id=?))))");
            arguments.add(user.id());
            arguments.add(user.id());
        }
        if (scenarioCode != null && !scenarioCode.isBlank()) {
            where.append(" AND s.code=?");
            arguments.add(code(scenarioCode));
        }
        if (domainCode != null && !domainCode.isBlank()) {
            String domain = domain(domainCode);
            domains.requireDomainRead(domain);
            where.append(" AND r.domain_code=?");
            arguments.add(domain);
        }
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM ai_scenario_run r JOIN ai_scenario s "
                + "ON s.id=r.scenario_id" + where, Long.class, arguments.toArray());
        long total = counted == null ? 0 : counted;
        List<RunView> items = List.of();
        if (request.offset() < total) {
            List<Object> pageArguments = new ArrayList<>(arguments);
            pageArguments.add(request.size());
            pageArguments.add(request.offset());
            items = jdbc.query(RUN_SELECT + where + " ORDER BY r.created_at DESC,r.id DESC LIMIT ? OFFSET ?",
                    this::runRow, pageArguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    public EvaluationBatch evaluate(EvaluateRequest request) {
        CurrentUser user = AuthContext.requireAnalyst();
        if (request == null) {
            throw ApiException.badRequest("评测请求不能为空");
        }
        Scenario scenario = requireScenario(request.scenarioCode());
        String domain = domain(request.domainCode());
        domains.requireDomainRead(domain);
        List<GoldenQuestion> golden = goldenQuestions(scenario, request.goldenQuestions());
        List<EvaluationView> results = new ArrayList<>(golden.size());
        int succeeded = 0;
        double scoreTotal = 0;
        for (int index = 0; index < golden.size(); index++) {
            GoldenQuestion question = normalizeGolden(golden.get(index), index);
            RunRequest runRequest = new RunRequest(question.question(), domain, request.modelId(),
                    request.humanReview(), request.useModel(), request.months(), request.taskId(), request.format());
            long started = System.nanoTime();
            RunView run = null;
            Throwable failure = null;
            try {
                run = run(scenario.code(), runRequest);
            }
            catch (RuntimeException exception) {
                failure = exception;
            }
            long latency = elapsed(started);
            EvaluationActual actual = actual(run, failure, domain);
            List<CheckResult> checks = checks(question, run);
            double score = score(run, failure, checks);
            boolean executionSucceeded = run != null && "SUCCEEDED".equals(run.status());
            if (executionSucceeded) {
                succeeded++;
            }
            scoreTotal += score;
            String notes = checks.stream().allMatch(CheckResult::passed)
                    ? EVALUATION_SCOPE + " 所有声明的 golden 检查通过。"
                    : EVALUATION_SCOPE + " 存在未通过的 golden 检查，详见 actual.checks；未补造通过结果。";
            String evaluationStatus = executionSucceeded ? "SUCCEEDED" : "FAILED";
            results.add(insertEvaluation(scenario, user, question, evaluationStatus, actual, latency, score, notes));
        }
        double average = golden.isEmpty() ? 0 : round(scoreTotal / golden.size());
        return new EvaluationBatch(scenario.code(), domain, golden.size(), succeeded, average, EVALUATION_SCOPE,
                List.copyOf(results));
    }

    public PageResponse<EvaluationView> evaluations(Integer page, Integer size, String scenarioCode) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> arguments = new ArrayList<>();
        if (!user.isAdmin()) {
            where.append(" AND e.user_id=?");
            arguments.add(user.id());
        }
        if (scenarioCode != null && !scenarioCode.isBlank()) {
            where.append(" AND s.code=?");
            arguments.add(code(scenarioCode));
        }
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM ai_evaluation e LEFT JOIN ai_scenario s "
                + "ON s.id=e.scenario_id" + where, Long.class, arguments.toArray());
        long total = counted == null ? 0 : counted;
        List<EvaluationView> items = List.of();
        if (request.offset() < total) {
            List<Object> pageArguments = new ArrayList<>(arguments);
            pageArguments.add(request.size());
            pageArguments.add(request.offset());
            items = jdbc.query(EVALUATION_SELECT + where + " ORDER BY e.created_at DESC,e.id DESC LIMIT ? OFFSET ?",
                    this::evaluationRow, pageArguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    private Outcome rootCause(String question, String domain, RunRequest request) {
        AgentTaskService.TaskDetail created = tasks.create(question, domain, request.humanReview());
        AgentTaskService.TaskDetail detail = tasks.execute(created.id());
        List<String> limitations = new ArrayList<>();
        limitations.add("根因场景提供维度贡献与证据，不将统计相关性表述为已证明的因果。");
        if (detail.requiresReview() && "WAITING_REVIEW".equals(detail.status())) {
            limitations.add("任务正在等待人工审核，当前答案不是已完成根因结论。");
        }
        String traceId = detail.steps().stream().filter(step -> step.traceId() != null && !step.traceId().isBlank())
                .reduce((first, second) -> second).map(AgentTaskService.AgentStep::traceId).orElse(null);
        String answer = detail.summary() == null || detail.summary().isBlank()
                ? "Agent 任务当前状态为 " + detail.status() + "，尚无最终结论。" : detail.summary();
        String error = "FAILED".equals(detail.status()) ? answer : null;
        return new Outcome(detail.status(), answer, detail.id(), traceId, List.of(), List.copyOf(limitations), detail,
                null, error);
    }

    private Outcome ordinaryChat(String question, RunRequest request) {
        ChatService.ChatAnswer answer = chat.ask(question, null, request.modelId(), Boolean.TRUE.equals(request.humanReview()));
        List<String> limitations = new ArrayList<>();
        if (answer.totalRows() > answer.rowCount()) {
            limitations.add("查询结果已截断，仅展示 " + answer.rowCount() + "/" + answer.totalRows() + " 行。");
        }
        if (answer.requiresReview()) {
            limitations.add("计划尚未执行，需人工审核后才能获得查询结论。");
        }
        limitations.add("回答须结合 SQL、实际行和 traceId 复核，不把规划文本当作额外事实证据。");
        return new Outcome(answer.requiresReview() ? "WAITING_REVIEW" : "SUCCEEDED", answer.answer(), null,
                answer.traceId(), List.of(), List.copyOf(limitations), answer, null, null);
    }

    private Outcome forecast(String question, String domain, RunRequest request) {
        int months = request.months() == null ? 3 : request.months();
        ForecastService.ForecastResponse forecast = forecasts.forecast(request.taskId().trim(), months, domain,
                AuthContext.current());
        String answer = "已基于任务 " + forecast.taskId() + " 的 RLS 数据范围生成 " + forecast.months()
                + " 个月统计外推，方法为 " + forecast.method() + "；请结合实际点和假设复核。";
        return new Outcome("SUCCEEDED", answer, forecast.taskId(), forecast.traceId(), List.of(),
                forecast.assumptions(), forecast, null, null);
    }

    private Outcome complianceRag(String question, String domain, RunRequest request) {
        RagService.RagResponse response = rag.ask(new RagService.RagRequest(question, domain, null,
                Boolean.TRUE.equals(request.useModel()), request.modelId()));
        List<String> limitations = new ArrayList<>();
        if (!response.sufficientEvidence()) {
            limitations.add("可访问域文档证据不足，回答没有补造合规结论。");
        }
        if (response.modelFallbackReason() != null && !response.modelFallbackReason().isBlank()) {
            limitations.add("模型未成功生成：" + response.modelFallbackReason());
        }
        limitations.add("RAG 回答仅限引用文本，不替代正式法律、审计或合规意见。");
        return new Outcome("SUCCEEDED", response.answer(), null, response.traceId(), response.citations(),
                List.copyOf(limitations), response, null, null);
    }

    private Outcome report(String question, RunRequest request) {
        if (request.taskId() == null || request.taskId().isBlank()) {
            return new Outcome("ACTION_REQUIRED",
                    "未生成报告。请先运行 ROOT_CAUSE 并获得 SUCCEEDED taskId，再以该 taskId 和所需 format 调用 REPORT。",
                    null, null, List.of(),
                    List.of("缺少 taskId；未创建 deliverable，未生成下载地址。", "支持格式：HTML、MARKDOWN、PPTX、JSON。"),
                    Map.of("requiredSteps", List.of("运行 ROOT_CAUSE", "确认任务 SUCCEEDED", "提交 taskId 与 format")), null,
                    null);
        }
        String format = request.format() == null || request.format().isBlank() ? "MARKDOWN" : request.format();
        DeliverableService.DeliverableView deliverable = deliverables.create(request.taskId().trim(),
                abbreviate(question, 200), format, AuthContext.current());
        return new Outcome("SUCCEEDED", "已基于实际任务生成 " + deliverable.format() + " 报告，下载地址："
                + deliverable.downloadUrl(), deliverable.taskId(), null, List.of(),
                List.of("报告内容来自任务已有证据；生成报告不会补充未验证的业务事实。"), deliverable, deliverable, null);
    }

    private void validateRouteInputs(String scenarioCode, RunRequest request) {
        if ("FORECAST".equals(scenarioCode) && (request.taskId() == null || request.taskId().isBlank())) {
            throw ApiException.badRequest("FORECAST 必须提供已成功 Agent 任务的 taskId");
        }
        if ("FORECAST".equals(scenarioCode) && request.months() != null
                && (request.months() < 1 || request.months() > 6)) {
            throw ApiException.badRequest("预测月数必须在 1 到 6 之间");
        }
    }

    private EvaluationActual actual(RunView run, Throwable failure, String domain) {
        if (run == null) {
            return new EvaluationActual(null, "FAILED", domain, false, safeError(failure), null, null, null, List.of(),
                    List.of("场景调用抛出错误，未获得成功运行结果。"), List.of());
        }
        boolean success = "SUCCEEDED".equals(run.status());
        String error = run.error();
        if (!success && (error == null || error.isBlank())) {
            error = "实际运行状态为 " + run.status() + "，未达到 SUCCEEDED";
        }
        return new EvaluationActual(run.runId(), run.status(), domain, success, error, run.answer(), run.taskId(),
                run.traceId(), run.citations(), run.limitations(), List.of());
    }

    private List<CheckResult> checks(GoldenQuestion golden, RunView run) {
        List<CheckResult> checks = new ArrayList<>();
        String expectedStatus = golden.expectedStatus() == null || golden.expectedStatus().isBlank() ? "SUCCEEDED"
                : golden.expectedStatus().trim().toUpperCase(Locale.ROOT);
        checks.add(new CheckResult("expectedStatus", run != null && expectedStatus.equals(run.status()),
                "expected=" + expectedStatus + ", actual=" + (run == null ? "NO_RUN" : run.status())));
        String answer = run == null || run.answer() == null ? "" : normalize(run.answer());
        if (golden.expectedAnswer() != null && !golden.expectedAnswer().isBlank()) {
            checks.add(new CheckResult("expectedAnswerContains", answer.contains(normalize(golden.expectedAnswer())),
                    "回答是否包含 expectedAnswer（不区分大小写）"));
        }
        for (String keyword : golden.requiredKeywords()) {
            if (keyword != null && !keyword.isBlank()) {
                checks.add(new CheckResult("keyword:" + keyword, answer.contains(normalize(keyword)),
                        "回答是否包含明确关键字"));
            }
        }
        if (Boolean.TRUE.equals(golden.requireCitations())) {
            checks.add(new CheckResult("citations", run != null && !run.citations().isEmpty(), "必须存在真实引用"));
        }
        if (Boolean.TRUE.equals(golden.requireTaskId())) {
            checks.add(new CheckResult("taskId", run != null && run.taskId() != null && !run.taskId().isBlank(),
                    "必须存在真实 taskId"));
        }
        if (Boolean.TRUE.equals(golden.requireDeliverable())) {
            checks.add(new CheckResult("deliverable", run != null && run.deliverable() != null
                    && run.deliverable().downloadUrl() != null, "必须存在真实 deliverable 和下载地址"));
        }
        return List.copyOf(checks);
    }

    private double score(RunView run, Throwable failure, List<CheckResult> checks) {
        if (failure != null || run == null || checks.isEmpty()) {
            return 0;
        }
        long passed = checks.stream().filter(CheckResult::passed).count();
        return round((double) passed / checks.size());
    }

    private EvaluationView insertEvaluation(Scenario scenario, CurrentUser user, GoldenQuestion golden, String status,
            EvaluationActual actual, long latency, double score, String notes) {
        List<CheckResult> checkResults = checks(golden, actual.runId() == null ? null : ownedRun(actual.runId(), user));
        EvaluationActual withChecks = actual.withChecks(checkResults);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("INSERT INTO ai_evaluation(scenario_id,user_id,question,status,"
                    + "expected_json,actual_json,latency_ms,score,notes) VALUES(?,?,?,?,?,?,?,?,?)",
                    new String[] { "id" });
            statement.setLong(1, scenario.id());
            statement.setLong(2, user.id());
            statement.setString(3, golden.question());
            statement.setString(4, status);
            statement.setString(5, writeJson(golden));
            statement.setString(6, writeJson(withChecks));
            statement.setLong(7, latency);
            statement.setDouble(8, score);
            statement.setString(9, abbreviate(notes, 2000));
            return statement;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("评测已写入但未返回 ID");
        }
        return ownedEvaluation(key.longValue(), user);
    }

    private List<GoldenQuestion> goldenQuestions(Scenario scenario, List<GoldenQuestion> requested) {
        if (requested != null && !requested.isEmpty()) {
            if (requested.size() > 20) {
                throw ApiException.badRequest("单次评测最多 20 条 golden questions");
            }
            // Preserve null elements until normalizeGolden so clients receive a
            // clear BAD_REQUEST instead of List.copyOf throwing NullPointerException.
            return requested;
        }
        boolean citations = "COMPLIANCE_RAG".equals(scenario.code());
        boolean task = "ROOT_CAUSE".equals(scenario.code()) || "FORECAST".equals(scenario.code());
        boolean deliverable = "REPORT".equals(scenario.code());
        return List.of(new GoldenQuestion("SEEDED_QUESTION_TEMPLATE", scenario.questionTemplate(), null, List.of(),
                citations, task, deliverable, "SUCCEEDED"));
    }

    private GoldenQuestion normalizeGolden(GoldenQuestion golden, int index) {
        if (golden == null) {
            throw ApiException.badRequest("golden question 不能为空");
        }
        String question = requireQuestion(golden.question());
        String id = golden.id() == null || golden.id().isBlank() ? "GOLDEN_" + (index + 1) : golden.id().trim();
        if (id.length() > 80) {
            throw ApiException.badRequest("golden question id 最多 80 字符");
        }
        List<String> keywords = golden.requiredKeywords() == null ? List.of() : golden.requiredKeywords().stream()
                .filter(item -> item != null && !item.isBlank()).map(String::trim).toList();
        if (keywords.size() > 20 || keywords.stream().anyMatch(item -> item.length() > 200)) {
            throw ApiException.badRequest("每条 golden question 最多 20 个关键字，且每个最多 200 字符");
        }
        if (golden.expectedAnswer() != null && golden.expectedAnswer().length() > 2000) {
            throw ApiException.badRequest("expectedAnswer 最多 2000 字符");
        }
        return new GoldenQuestion(id, question, golden.expectedAnswer(), keywords, golden.requireCitations(),
                golden.requireTaskId(), golden.requireDeliverable(), golden.expectedStatus());
    }

    private Scenario requireScenario(String rawCode) {
        String code = code(rawCode);
        List<Scenario> scenarios = jdbc.query("SELECT id,code,name,scenario_type,description,question_template,"
                + "required_capability,enabled,created_at FROM ai_scenario WHERE code=?", this::scenarioRecord, code);
        if (scenarios.isEmpty()) {
            throw ApiException.notFound("AI 场景不存在");
        }
        Scenario scenario = scenarios.get(0);
        if (!scenario.enabled()) {
            throw ApiException.forbidden("AI 场景已停用");
        }
        return scenario;
    }

    private RunView ownedRun(String id, CurrentUser user) {
        List<RunView> runs = jdbc.query(RUN_SELECT + "WHERE r.id=? AND r.user_id=?", this::runRow, id, user.id());
        if (runs.isEmpty()) {
            throw ApiException.notFound("AI 场景运行不存在或无权访问");
        }
        return runs.get(0);
    }

    private EvaluationView ownedEvaluation(long id, CurrentUser user) {
        List<EvaluationView> evaluations = jdbc.query(EVALUATION_SELECT + "WHERE e.id=? AND e.user_id=?",
                this::evaluationRow, id, user.id());
        if (evaluations.isEmpty()) {
            throw ApiException.notFound("AI 评测不存在或无权访问");
        }
        return evaluations.get(0);
    }

    private void complete(String runId, Outcome outcome, long durationMs) {
        RunEvidence evidence = new RunEvidence(outcome.error(), outcome.citations(), outcome.limitations(),
                outcome.details(), outcome.deliverable(), durationMs);
        jdbc.update("UPDATE ai_scenario_run SET status=?,answer=?,task_id=?,trace_id=?,evidence_json=?,"
                + "completed_at=CURRENT_TIMESTAMP WHERE id=?", outcome.status(), outcome.answer(), outcome.taskId(),
                outcome.traceId(), writeJson(evidence), runId);
    }

    private ScenarioView scenarioRow(ResultSet rs, int row) throws SQLException {
        Scenario scenario = scenarioRecord(rs, row);
        return new ScenarioView(scenario.id(), scenario.code(), scenario.name(), scenario.scenarioType(),
                scenario.description(), scenario.questionTemplate(), scenario.requiredCapability(), scenario.enabled(),
                scenario.createdAt());
    }

    private Scenario scenarioRecord(ResultSet rs, int row) throws SQLException {
        return new Scenario(rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("scenario_type"), rs.getString("description"), rs.getString("question_template"),
                rs.getString("required_capability"), rs.getBoolean("enabled"), time(rs.getTimestamp("created_at")));
    }

    private RunView runRow(ResultSet rs, int row) throws SQLException {
        RunEvidence evidence = readEvidence(rs.getString("evidence_json"));
        return new RunView(rs.getString("id"), rs.getString("scenario_code"), rs.getString("scenario_name"),
                rs.getLong("user_id"), rs.getString("domain_code"), rs.getString("question"), rs.getString("status"),
                rs.getString("answer"), rs.getString("task_id"), rs.getString("trace_id"), evidence.citations(),
                evidence.limitations(), evidence.details(), evidence.deliverable(), evidence.error(),
                evidence.durationMs(), time(rs.getTimestamp("created_at")), time(rs.getTimestamp("completed_at")));
    }

    private EvaluationView evaluationRow(ResultSet rs, int row) throws SQLException {
        try {
            GoldenQuestion expected = json.readValue(rs.getString("expected_json"), GoldenQuestion.class);
            EvaluationActual actual = json.readValue(rs.getString("actual_json"), EvaluationActual.class);
            return new EvaluationView(rs.getLong("id"), rs.getString("scenario_code"), rs.getLong("user_id"),
                    rs.getString("question"), rs.getString("status"), expected, actual, rs.getLong("latency_ms"),
                    rs.getDouble("score"), rs.getString("notes"), time(rs.getTimestamp("created_at")));
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("AI 评测证据无法读取", exception);
        }
    }

    private RunEvidence readEvidence(String value) {
        if (value == null || value.isBlank()) {
            return RunEvidence.empty("UNKNOWN");
        }
        try {
            return json.readValue(value, RunEvidence.class);
        }
        catch (JsonProcessingException exception) {
            return new RunEvidence("运行证据无法读取", List.of(), List.of("evidence_json 格式异常，未推测运行证据。"), null,
                    null, 0);
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("AI 场景证据序列化失败", exception);
        }
    }

    private static CapabilityView capability(String code, String service, String inputs, String outputs,
            String limitation) {
        return new CapabilityView(code, service, inputs, outputs, limitation);
    }

    private static String requireQuestion(String question) {
        if (question == null || question.isBlank() || question.length() > 2000) {
            throw ApiException.badRequest("问题不能为空且最多 2000 字符");
        }
        return question.trim();
    }

    private static String code(String value) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest("场景编码不能为空");
        }
        String code = value.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z][A-Z0-9_]{0,79}")) {
            throw ApiException.badRequest("场景编码格式不正确");
        }
        return code;
    }

    private static String domain(String value) {
        return DomainService.domainCode(value == null || value.isBlank() ? "GLOBAL" : value);
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String safeError(Throwable error) {
        if (error == null) {
            return "场景调用失败";
        }
        String message = error instanceof ApiException && error.getMessage() != null ? error.getMessage()
                : "场景执行失败（" + error.getClass().getSimpleName() + "），请检查服务配置与审计日志";
        String safe = message.replaceAll("[\\p{Cntrl}]", " ").trim();
        return abbreviate(safe.isEmpty() ? "场景执行失败" : safe, 1000);
    }

    private static String abbreviate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max - 1) + "…";
    }

    private static long elapsed(long started) {
        return Math.max(0, (System.nanoTime() - started) / 1_000_000);
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000D;
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Scenario(long id, String code, String name, String scenarioType, String description,
            String questionTemplate, String requiredCapability, boolean enabled, LocalDateTime createdAt) {
    }

    private record Outcome(String status, String answer, String taskId, String traceId,
            List<RagService.Citation> citations, List<String> limitations, Object details,
            DeliverableService.DeliverableView deliverable, String error) {
    }

    public record ScenarioView(long id, String code, String name, String scenarioType, String description,
            String questionTemplate, String requiredCapability, boolean enabled, LocalDateTime createdAt) {
    }

    public record CapabilityView(String code, String service, String requiredInputs, String evidenceOutputs,
            String limitation) {
    }

    public record ResearchView(String product, String researchedCapability) {
    }

    public record CapabilityMap(List<CapabilityView> capabilities, List<ResearchView> commercialResearch,
            String researchDisclaimer, String evaluationScope) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RunRequest(@NotBlank @Size(max = 2000) String question, @Size(max = 80) String domainCode,
            Long modelId, Boolean humanReview, Boolean useModel, @Min(1) @Max(6) Integer months,
            @Size(max = 36) String taskId, @Size(max = 20) String format) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GoldenQuestion(String id, @NotBlank @Size(max = 2000) String question,
            @Size(max = 2000) String expectedAnswer, @Size(max = 20) List<@Size(max = 200) String> requiredKeywords,
            Boolean requireCitations, Boolean requireTaskId, Boolean requireDeliverable,
            @Size(max = 30) String expectedStatus) {
        public GoldenQuestion {
            requiredKeywords = requiredKeywords == null ? List.of()
                    : requiredKeywords.stream().filter(item -> item != null).toList();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EvaluateRequest(@NotBlank String scenarioCode,
            @Valid @Size(max = 20) List<GoldenQuestion> goldenQuestions, @Size(max = 80) String domainCode,
            Long modelId, Boolean humanReview, Boolean useModel, @Min(1) @Max(6) Integer months,
            @Size(max = 36) String taskId, @Size(max = 20) String format) {
    }

    public record RunEvidence(String error, List<RagService.Citation> citations, List<String> limitations,
            Object details, DeliverableService.DeliverableView deliverable, long durationMs) {
        public RunEvidence {
            citations = citations == null ? List.of() : List.copyOf(citations);
            limitations = limitations == null ? List.of() : List.copyOf(limitations);
        }

        static RunEvidence empty(String status) {
            return new RunEvidence(null, List.of(), List.of("运行状态：" + status), null, null, 0);
        }
    }

    public record RunView(String runId, String scenarioCode, String scenarioName, long userId, String domainCode,
            String question, String status, String answer, String taskId, String traceId,
            List<RagService.Citation> citations, List<String> limitations, Object evidence,
            DeliverableService.DeliverableView deliverable, String error, long durationMs, LocalDateTime createdAt,
            LocalDateTime completedAt) {
    }

    public record CheckResult(String name, boolean passed, String detail) {
    }

    public record EvaluationActual(String runId, String runStatus, String domainCode, boolean success, String error,
            String answer, String taskId, String traceId, List<RagService.Citation> citations,
            List<String> limitations, List<CheckResult> checks) {
        public EvaluationActual {
            citations = citations == null ? List.of() : List.copyOf(citations);
            limitations = limitations == null ? List.of() : List.copyOf(limitations);
            checks = checks == null ? List.of() : List.copyOf(checks);
        }

        EvaluationActual withChecks(List<CheckResult> value) {
            return new EvaluationActual(runId, runStatus, domainCode, success, error, answer, taskId, traceId, citations,
                    limitations, value);
        }
    }

    public record EvaluationView(long id, String scenarioCode, long userId, String question, String status,
            GoldenQuestion expected, EvaluationActual actual, long latencyMs, double score, String notes,
            LocalDateTime createdAt) {
    }

    public record EvaluationBatch(String scenarioCode, String domainCode, int total, int succeeded,
            double averageScore, String metricScope, List<EvaluationView> items) {
    }

}
