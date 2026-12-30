/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Builds grounded deliverable content from completed task and step records. */
@Service
public class AnalysisNarrativeService {

    private static final int MAX_STEPS = 200;

    private static final int MAX_TABLE_ROWS = 50;

    private static final int MAX_TABLE_COLUMNS = 20;

    private static final int MAX_CONTRIBUTIONS = 30;

    private static final int MAX_JSON_LENGTH = 2_000_000;

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    public AnalysisNarrativeService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public AnalysisNarrative analyze(String taskId, String deliverableTitle) {
        return analyze(taskId, deliverableTitle, AuthContext.current());
    }

    public AnalysisNarrative analyze(String taskId, String deliverableTitle, CurrentUser user) {
        AgentTaskSnapshot task = findTask(taskId);
        if (!user.isAdmin() && !user.id().equals(task.userId())) {
            throw ApiException.forbidden("无权使用其他用户的 Agent 任务生成交付物");
        }
        if (!"SUCCEEDED".equals(task.status())) {
            throw ApiException.badRequest("仅已成功完成的 Agent 任务可以生成交付物");
        }
        List<AgentStepSnapshot> steps = jdbc.query("SELECT id,sequence_no,step_type,title,status,output_json,sql_text,"
                + "trace_id,error_message FROM agent_step WHERE task_id=? ORDER BY sequence_no,id LIMIT " + MAX_STEPS,
                (rs, rowNum) -> mapStep(rs), task.id());
        if (steps.isEmpty()) {
            throw ApiException.badRequest("已完成任务没有可交付的真实步骤证据");
        }
        return buildNarrative(task, steps, deliverableTitle);
    }

    private AnalysisNarrative buildNarrative(AgentTaskSnapshot task, List<AgentStepSnapshot> steps, String title) {
        List<AnalysisNarrative.Finding> findings = new ArrayList<>();
        List<AnalysisNarrative.Evidence> evidence = new ArrayList<>();
        List<AnalysisNarrative.QueryTable> tables = new ArrayList<>();
        List<AnalysisNarrative.DimensionContribution> contributions = new ArrayList<>();
        List<String> persistedSuggestions = new ArrayList<>();
        Set<String> limitations = new LinkedHashSet<>();
        limitations.add("本交付仅基于已持久化的任务步骤、SQL、查询结果与 trace，不构成因果证明。");
        limitations.add("维度贡献度是实际查询结果中的数值占比，不代表因果贡献或 AI 预测。");

        for (AgentStepSnapshot step : steps) {
            ParsedOutput parsed = parseOutput(step.outputJson(), limitations, step.id());
            String sql = firstNonBlank(step.sql(), parsed.sql());
            String traceId = firstNonBlank(step.traceId(), parsed.traceId());
            AnalysisNarrative.QueryTable table = toTable(step, parsed.result(), sql, traceId, limitations);
            if (table != null) {
                tables.add(table);
                addContributions(table, contributions, limitations);
            }
            evidence.add(toEvidence(task.id(), step, sql, traceId, parsed));
            persistedSuggestions.addAll(parsed.recommendations());
            limitations.addAll(parsed.warnings());
            if (isSuccessful(step.status())) {
                findings.add(toFinding(step, traceId, table, parsed.narrativeText()));
            }
            else {
                limitations.add("步骤 " + step.id() + " 的状态为 " + step.status() + "，仅保留为过程证据，不作为成功结论。");
            }
        }
        if (tables.isEmpty()) {
            limitations.add("步骤输出中没有可识别的结构化查询表，因此未生成维度数值或图表数据。");
        }
        if (contributions.isEmpty()) {
            limitations.add("未识别到可计算的实际维度数值，未补造贡献度。");
        }
        if (evidence.stream().anyMatch(item -> item.sql() == null || item.sql().isBlank())) {
            limitations.add("部分步骤没有持久化 SQL；这些步骤仅引用其原始输出和 trace。");
        }
        if (evidence.stream().anyMatch(item -> item.traceId() == null || item.traceId().isBlank())) {
            limitations.add("部分步骤没有查询 trace ID；其步骤 ID 和原始输出仍保留在证据中。");
        }

        String overview = "任务已完成，共持久化 " + steps.size() + " 个步骤，形成 " + evidence.size()
                + " 条步骤证据，识别 " + tables.size() + " 组结构化结果。";
        String storedSummary = trimToEmpty(task.summary());
        String summary = storedSummary.isEmpty() ? overview : storedSummary + "\n\n" + overview;
        List<String> suggestions = buildSuggestions(contributions, evidence, persistedSuggestions);
        return new AnalysisNarrative(task.id(), title, task.question(), task.domainCode(), task.status(),
                OffsetDateTime.now(ZoneOffset.UTC).toString(), storedSummary, task.confidence(), summary, findings,
                contributions, suggestions, List.copyOf(limitations), evidence, tables);
    }

    private AgentTaskSnapshot findTask(String taskId) {
        if (taskId == null || taskId.isBlank() || taskId.length() > 36) {
            throw ApiException.badRequest("taskId 格式不正确");
        }
        List<AgentTaskSnapshot> tasks = jdbc.query("SELECT id,user_id,domain_code,question,status,summary,confidence "
                + "FROM agent_task WHERE id=?", (rs, rowNum) -> new AgentTaskSnapshot(rs.getString("id"),
                        rs.getLong("user_id"), rs.getString("domain_code"), rs.getString("question"),
                        rs.getString("status"), rs.getString("summary"), nullableDouble(rs, "confidence")),
                taskId);
        if (tasks.isEmpty()) {
            throw ApiException.notFound("Agent 任务不存在");
        }
        return tasks.get(0);
    }

    private AgentStepSnapshot mapStep(ResultSet rs) throws SQLException {
        return new AgentStepSnapshot(rs.getLong("id"), rs.getInt("sequence_no"), rs.getString("step_type"),
                rs.getString("title"), rs.getString("status"), rs.getString("output_json"), rs.getString("sql_text"),
                rs.getString("trace_id"), rs.getString("error_message"));
    }

    private ParsedOutput parseOutput(String raw, Set<String> limitations, long stepId) {
        if (raw == null || raw.isBlank()) {
            return ParsedOutput.empty();
        }
        if (raw.length() > MAX_JSON_LENGTH) {
            limitations.add("步骤 " + stepId + " 的输出超过解析上限，仅保留有界原文摘录。");
            return ParsedOutput.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode result = findQueryResult(root, 0);
            String narrativeText = findText(root, 0, "summary", "finding", "conclusion", "narrative", "answer",
                    "validationSummary", "rootCause");
            String sql = findText(root, 0, "sql", "sqlText");
            String traceId = findText(root, 0, "traceId", "trace_id");
            List<AnalysisNarrative.DocumentCitation> citations = findCitations(root, 0);
            List<String> warnings = new ArrayList<>(findTextArray(root, "warnings"));
            String analysisMode = findText(root, 0, "analysisMode");
            String plannerMode = findText(root, 0, "plannerMode");
            if (analysisMode != null || plannerMode != null) {
                warnings.add("持久化分析标记：analysisMode=" + nullText(analysisMode) + "，plannerMode="
                        + nullText(plannerMode) + "；该标记不代表外部 AI 预测或因果证明。");
            }
            List<String> recommendations = findTextArray(root, "recommendations");
            if (narrativeText == null) {
                narrativeText = comparisonText(root);
            }
            return new ParsedOutput(result, narrativeText, sql, traceId, citations, warnings, recommendations);
        }
        catch (JsonProcessingException ex) {
            limitations.add("步骤 " + stepId + " 的 output_json 无法解析，未将其解释为结构化结论。");
            return ParsedOutput.empty();
        }
    }

    private JsonNode findQueryResult(JsonNode node, int depth) {
        if (node == null || depth > 5) {
            return null;
        }
        if (node.isObject()) {
            if (node.path("columns").isArray() && node.path("rows").isArray()) {
                return node;
            }
            var fields = node.fields();
            while (fields.hasNext()) {
                JsonNode found = findQueryResult(fields.next().getValue(), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private String findText(JsonNode node, int depth, String... names) {
        if (node == null || depth > 4 || !node.isObject()) {
            return null;
        }
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && value.isValueNode() && !value.isNull()) {
                String text = bounded(value.asText(), 6000);
                if (!text.isBlank()) {
                    return text;
                }
            }
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            String found = findText(fields.next().getValue(), depth + 1, names);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private List<AnalysisNarrative.DocumentCitation> findCitations(JsonNode node, int depth) {
        if (node == null || depth > 5 || !node.isObject()) {
            return List.of();
        }
        JsonNode citations = node.get("citations");
        if (citations != null && citations.isArray()) {
            List<AnalysisNarrative.DocumentCitation> result = new ArrayList<>();
            for (JsonNode citation : citations) {
                if (result.size() >= 20) {
                    break;
                }
                if (!citation.isObject()) {
                    continue;
                }
                result.add(new AnalysisNarrative.DocumentCitation(text(citation.get("documentId"), 100),
                        text(citation.get("chunkId"), 100),
                        firstNonBlank(text(citation.get("source"), 500), text(citation.get("title"), 500)),
                        firstNonBlank(text(citation.get("snippet"), 2000), text(citation.get("text"), 2000))));
            }
            return List.copyOf(result);
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            List<AnalysisNarrative.DocumentCitation> found = findCitations(fields.next().getValue(), depth + 1);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    private AnalysisNarrative.QueryTable toTable(AgentStepSnapshot step, JsonNode result, String sql, String traceId,
            Set<String> limitations) {
        if (result == null) {
            return null;
        }
        List<String> columns = new ArrayList<>();
        for (JsonNode column : result.path("columns")) {
            if (columns.size() >= MAX_TABLE_COLUMNS) {
                break;
            }
            columns.add(bounded(column.asText(), 200));
        }
        if (columns.isEmpty()) {
            return null;
        }
        List<List<Object>> rows = new ArrayList<>();
        for (JsonNode sourceRow : result.path("rows")) {
            if (rows.size() >= MAX_TABLE_ROWS) {
                break;
            }
            List<Object> row = new ArrayList<>(columns.size());
            for (int column = 0; column < columns.size(); column++) {
                JsonNode cell = sourceRow.isArray() ? sourceRow.get(column)
                        : sourceRow.isObject() ? sourceRow.get(columns.get(column)) : null;
                row.add(scalar(cell));
            }
            rows.add(row);
        }
        int sourceRowCount = result.path("rowCount").canConvertToInt() ? result.path("rowCount").intValue() : rows.size();
        int totalRows = result.path("totalRows").canConvertToInt() ? result.path("totalRows").intValue()
                : sourceRowCount;
        boolean truncated = result.path("truncated").asBoolean(false) || totalRows > rows.size()
                || result.path("rows").size() > rows.size() || result.path("columns").size() > columns.size();
        if (truncated) {
            limitations.add("步骤 " + step.id() + " 的结果在交付中为有界摘录；占比只基于已展示实际行。");
        }
        return new AnalysisNarrative.QueryTable(step.id(), step.sequenceNo(), step.stepType(), step.title(), traceId,
                sql, columns, rows, Math.max(sourceRowCount, rows.size()), truncated);
    }

    private Object scalar(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        if (value.isNumber()) {
            return value.numberValue();
        }
        if (value.isBoolean()) {
            return value.booleanValue();
        }
        return bounded(value.isTextual() ? value.textValue() : value.toString(), 1000);
    }

    private String comparisonText(JsonNode root) {
        if (root == null || !root.isObject() || !root.has("currentRevenue")) {
            return null;
        }
        List<String> facts = new ArrayList<>();
        for (String field : List.of("currentRevenue", "baselineRevenue", "previousYearRevenue", "momGrowthRate",
                "yoyGrowthRate")) {
            JsonNode value = root.get(field);
            if (value != null && value.isValueNode() && !value.isNull()) {
                facts.add(field + "=" + value.asText());
            }
        }
        return facts.isEmpty() ? null : "持久化对比结果：" + String.join("，", facts) + "。";
    }

    private List<String> findTextArray(JsonNode root, String fieldName) {
        JsonNode array = root == null ? null : root.get(fieldName);
        if (array == null || !array.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            if (values.size() >= 20) {
                break;
            }
            String value;
            if (item.isValueNode() && !item.isNull()) {
                value = item.asText();
            }
            else if (item.isObject()) {
                value = findText(item, 0, "text", "recommendation", "message", "description", "title");
            }
            else {
                continue;
            }
            if (value != null && !value.isBlank()) {
                values.add(bounded(value, 2000));
            }
        }
        return List.copyOf(values);
    }

    private void addContributions(AnalysisNarrative.QueryTable table,
            List<AnalysisNarrative.DimensionContribution> target, Set<String> limitations) {
        if (table.columns().size() < 2 || target.size() >= MAX_CONTRIBUTIONS) {
            return;
        }
        List<NumericDimension> numericRows = new ArrayList<>();
        double total = 0;
        boolean nonNegative = true;
        for (List<Object> row : table.rows()) {
            if (row.size() < 2 || row.get(0) == null || !(row.get(1) instanceof Number number)) {
                continue;
            }
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                continue;
            }
            numericRows.add(new NumericDimension(String.valueOf(row.get(0)), value));
            total += value;
            nonNegative &= value >= 0;
        }
        if (numericRows.isEmpty()) {
            return;
        }
        boolean percentage = nonNegative && Double.isFinite(total) && total > 0;
        if (!percentage) {
            limitations.add("步骤 " + table.stepId() + " 含负数或零合计，未计算误导性的贡献百分比。");
        }
        for (NumericDimension row : numericRows) {
            if (target.size() >= MAX_CONTRIBUTIONS) {
                break;
            }
            Double share = percentage ? row.value() / total * 100 : null;
            target.add(new AnalysisNarrative.DimensionContribution(row.dimension(), table.columns().get(1), row.value(),
                    share, table.stepId(), table.traceId()));
        }
    }

    private AnalysisNarrative.Finding toFinding(AgentStepSnapshot step, String traceId,
            AnalysisNarrative.QueryTable table, String narrativeText) {
        String statement;
        if (narrativeText != null && !narrativeText.isBlank()) {
            statement = narrativeText;
        }
        else if (table != null) {
            statement = "持久化结果包含 " + table.sourceRowCount() + " 行；本交付展示其中 " + table.rows().size()
                    + " 行实际数据。";
        }
        else {
            statement = "步骤已持久化为成功状态；未提供可解析的文字结论，请查阅原始步骤证据。";
        }
        return new AnalysisNarrative.Finding(step.id(), step.sequenceNo(), step.stepType(), step.title(), statement,
                traceId);
    }

    private AnalysisNarrative.Evidence toEvidence(String taskId, AgentStepSnapshot step, String sql, String traceId,
            ParsedOutput parsed) {
        List<String> links = new ArrayList<>();
        String encodedTask = UriUtils.encodePathSegment(taskId, UTF_8);
        links.add("/api/traces/" + encodedTask + "#step-" + step.id());
        links.add("/api/agent/tasks/" + encodedTask + "/trace#step-" + step.id());
        if (traceId != null && !traceId.isBlank()) {
            links.add("/api/audit/" + UriUtils.encodePathSegment(traceId, UTF_8));
        }
        return new AnalysisNarrative.Evidence(step.id(), step.sequenceNo(), step.stepType(), step.title(), step.status(),
                traceId, bounded(sql, 20_000), bounded(step.outputJson(), 4000), bounded(step.errorMessage(), 1000),
                links, parsed.citations());
    }

    private List<String> buildSuggestions(List<AnalysisNarrative.DimensionContribution> contributions,
            List<AnalysisNarrative.Evidence> evidence, List<String> persistedSuggestions) {
        List<String> result = new ArrayList<>();
        persistedSuggestions.stream().limit(10)
                .forEach(item -> result.add("任务步骤建议：" + item));
        contributions.stream().filter(item -> item.sharePercent() != null).limit(3).forEach(item -> result.add(
                "建议优先结合步骤 " + item.stepId() + " 的 SQL/trace 复核维度「" + item.dimension() + "」的指标 "
                        + item.metric() + "（已展示实际行占比 " + formatPercent(item.sharePercent())
                        + "）；这只是贡献分析，不是因果结论。"));
        if (evidence.stream().anyMatch(item -> !isSuccessful(item.status()))) {
            result.add("任务包含失败或修正过程，建议同时复核原始步骤与后续验证证据，再执行任何业务动作。");
        }
        result.add("建议沿证据链接复核步骤、SQL 与查询 trace，并结合业务背景验证后再制定行动方案。");
        return List.copyOf(result);
    }

    private boolean isSuccessful(String status) {
        return "SUCCEEDED".equals(status) || "SUCCESS".equals(status) || "COMPLETED".equals(status);
    }

    private String formatPercent(double value) {
        return String.format(Locale.ROOT, "%.2f%%", value);
    }

    private String text(JsonNode value, int maxLength) {
        return value == null || value.isNull() ? null : bounded(value.asText(), maxLength);
    }

    private String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private String nullText(String value) {
        return value == null || value.isBlank() ? "未记录" : value;
    }

    private String bounded(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "…";
    }

    private Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private record AgentTaskSnapshot(String id, long userId, String domainCode, String question, String status,
            String summary, Double confidence) {
    }

    private record AgentStepSnapshot(long id, int sequenceNo, String stepType, String title, String status,
            String outputJson, String sql, String traceId, String errorMessage) {
    }

    private record NumericDimension(String dimension, double value) {
    }

    private record ParsedOutput(JsonNode result, String narrativeText, String sql, String traceId,
            List<AnalysisNarrative.DocumentCitation> citations, List<String> warnings, List<String> recommendations) {

        private static ParsedOutput empty() {
            return new ParsedOutput(null, null, null, null, List.of(), List.of(), List.of());
        }
    }
}
