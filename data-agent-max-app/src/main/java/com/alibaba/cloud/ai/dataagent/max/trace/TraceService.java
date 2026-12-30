/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.trace;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.agent.AgentTaskService;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class TraceService {

    private final AgentTaskService tasks;

    private final JdbcTemplate jdbc;

    public TraceService(AgentTaskService tasks, JdbcTemplate jdbc) {
        this.tasks = tasks;
        this.jdbc = jdbc;
    }

    public PageResponse<TraceListItem> list(Integer page, Integer size) {
        PageResponse<AgentTaskService.TaskListItem> taskPage = tasks.list(page, size);
        List<TraceListItem> items = taskPage.items().stream().map(task -> {
            Number stepCount = jdbc.queryForObject("SELECT COUNT(*) FROM agent_step WHERE task_id=?", Number.class,
                    task.id());
            Number queryCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM agent_step WHERE task_id=? AND sql_text IS NOT NULL", Number.class, task.id());
            List<String> lastTrace = jdbc.query("SELECT trace_id FROM agent_step WHERE task_id=? AND trace_id IS NOT NULL "
                    + "ORDER BY sequence_no DESC,id DESC LIMIT 1", (rs, rowNum) -> rs.getString(1), task.id());
            return new TraceListItem(task.id(), task.question(), task.domainCode(), task.status(), task.userId(),
                    task.createdAt(), task.updatedAt(), stepCount == null ? 0 : stepCount.longValue(),
                    queryCount == null ? 0 : queryCount.longValue(), lastTrace.isEmpty() ? null : lastTrace.get(0),
                    task.summary());
        }).toList();
        return new PageResponse<>(items, taskPage.page(), taskPage.size(), taskPage.total(), taskPage.totalPages());
    }

    public TraceDetail get(String taskId) {
        AgentTaskService.TaskDetail task = tasks.get(taskId);
        List<Map<String, Object>> evidence = new ArrayList<>();
        List<Map<String, Object>> explanations = new ArrayList<>();
        Set<String> warnings = new LinkedHashSet<>();
        for (AgentTaskService.AgentStep step : task.steps()) {
            Map<String, Object> output = objectMap(step.output());
            if (step.sql() != null && !step.sql().isBlank()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("stepId", step.id());
                item.put("stepType", step.stepType());
                item.put("traceId", step.traceId());
                item.put("metric", metricName(step));
                item.put("explanation", step.title());
                item.put("sql", step.sql());
                item.put("status", step.status());
                item.put("columns", output.get("columns"));
                item.put("rows", output.get("rows"));
                item.put("rowCount", output.get("rowCount"));
                item.put("totalRows", output.get("totalRows"));
                item.put("truncated", output.get("truncated"));
                item.put("errorMessage", step.errorMessage());
                evidence.add(item);
            }
            Object cited = output.get("evidence");
            if (cited instanceof List<?> list) {
                for (Object value : list) {
                    if (value instanceof Map<?, ?> citation) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        citation.forEach((key, valueItem) -> item.put(String.valueOf(key), valueItem));
                        evidence.add(item);
                    }
                }
            }
            collectWarnings(output.get("warnings"), warnings);
            explanations.add(explanation(step));
        }
        return new TraceDetail(task, task.steps(), List.copyOf(evidence), List.copyOf(explanations), List.copyOf(warnings));
    }

    private static Map<String, Object> explanation(AgentTaskService.AgentStep step) {
        Map<String, Object> explanation = new LinkedHashMap<>();
        explanation.put("stepId", step.id());
        explanation.put("traceId", step.traceId());
        explanation.put("stepType", step.stepType());
        explanation.put("title", step.title());
        String text = switch (step.stepType()) {
            case "SEMANTIC_QUERY" -> "净销售额为订单净金额之和；当前、基期和去年同期使用同一用户 RLS 范围。";
            case "COMPARISON" -> "同环比=(当前值-可比基期值)/可比基期值；缺失或零基期返回 null。";
            case "DRILLDOWN", "CORRECTION" -> "delta=currentRevenue-baselineRevenue；declineAmount 仅对负 delta 排名。";
            case "VALIDATION" -> "空结果、截断和维度汇总不一致会明确失败；警告不会被隐藏。";
            case "DELIVERY" -> "贡献排名是算术分解与相关结构，不是因果证明；结论引用 stepId 和 traceId。";
            default -> step.title();
        };
        explanation.put("explanation", text);
        return explanation;
    }

    private static String metricName(AgentTaskService.AgentStep step) {
        return switch (step.stepType()) {
            case "SEMANTIC_QUERY" -> "revenue,orders";
            case "DRILLDOWN", "CORRECTION" -> "current_revenue,baseline_revenue,delta";
            default -> step.stepType().toLowerCase();
        };
    }

    private static Map<String, Object> objectMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private static void collectWarnings(Object value, Set<String> warnings) {
        if (value instanceof List<?> list) {
            list.stream().filter(item -> item != null).map(String::valueOf).forEach(warnings::add);
        }
    }

    public record TraceListItem(String taskId, String question, String domainCode, String status, long userId,
            LocalDateTime createdAt, LocalDateTime updatedAt, long stepCount, long queryCount, String lastTraceId,
            String summary) {
    }

    public record TraceDetail(AgentTaskService.TaskDetail task, List<AgentTaskService.AgentStep> timeline,
            List<Map<String, Object>> evidence, List<Map<String, Object>> metricExplanations, List<String> warnings) {

        public TraceDetail {
            timeline = List.copyOf(timeline);
            evidence = List.copyOf(evidence);
            metricExplanations = List.copyOf(metricExplanations);
            warnings = List.copyOf(warnings);
        }

    }

}
