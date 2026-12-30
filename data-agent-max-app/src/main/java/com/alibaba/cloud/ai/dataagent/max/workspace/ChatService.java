/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.ai.AiPlanner;
import com.alibaba.cloud.ai.dataagent.max.ai.PlanResult;
import com.alibaba.cloud.ai.dataagent.max.ai.PlanStep;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.Statement;

@Service
public class ChatService {

    private final JdbcTemplate jdbc;
    private final AiPlanner planner;
    private final QueryExecutionService queries;
    private final ObjectMapper objectMapper;

    public ChatService(JdbcTemplate jdbc, AiPlanner planner, QueryExecutionService queries, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.planner = planner;
        this.queries = queries;
        this.objectMapper = objectMapper;
    }

    public ChatAnswer ask(String question, String sessionId, Long modelId, boolean humanReview) {
        CurrentUser user = AuthContext.current();
        String session = sessionId == null || sessionId.isBlank() ? createSession(user, question) : sessionId;
        requireSessionAccess(session, user);
        String context = contextualQuestion(session, question);
        insertUserMessage(session, question);
        long started = System.nanoTime();
        PlanResult plan = planner.plan(context, modelId);
        if (humanReview) {
            return new ChatAnswer(session, null, UUID.randomUUID().toString(),
                    "计划已生成但尚未执行。请核对 SQL、指标和过滤条件后再次提交执行。", plan.sql(), List.of(), List.of(), 0, 0,
                    null, plan.steps(), model(plan), plan.confidence(), 0, true);
        }
        QueryExecutionService.QueryResult result = queries.execute(plan.sql(), user, question, plan.provider());
        String answer = narrative(plan, result);
        Long messageId = insertAssistantMessage(session, answer, result);
        jdbc.update("UPDATE chat_session SET updated_at=CURRENT_TIMESTAMP,title=LEFT(?,200) WHERE id=?", question, session);
        List<PlanStep> steps = new ArrayList<>(plan.steps());
        steps.add(new PlanStep("安全执行与结果校验", "SUCCESS", result.executionMs(),
                "只读连接 · 行数上限 · 区域权限 · 审计 Trace " + result.traceId()));
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        return new ChatAnswer(session, messageId, result.traceId(), answer, result.sql(), result.columns(), result.rows(),
                result.rowCount(), result.totalRows(), result.chart(), List.copyOf(steps), model(plan), plan.confidence(),
                elapsed, false);
    }

    public List<Map<String, Object>> sessions() {
        CurrentUser user = AuthContext.current();
        return jdbc.queryForList("SELECT id,title,agent_name AS \"agentName\",created_at AS \"createdAt\","
                + "updated_at AS \"updatedAt\",(SELECT COUNT(*) FROM chat_message m WHERE m.session_id=s.id) "
                + "AS \"messageCount\" FROM chat_session s WHERE user_id=? ORDER BY updated_at DESC,id DESC LIMIT 200",
                user.id());
    }

    public String newSession(String title) {
        CurrentUser user = AuthContext.current();
        return createSession(user, title == null || title.isBlank() ? "新建分析会话" : title);
    }

    public List<Map<String, Object>> messages(String sessionId) {
        CurrentUser user = AuthContext.current();
        requireSessionAccess(sessionId, user);
        return jdbc.queryForList("SELECT id,session_id AS \"sessionId\",role,content,sql_text AS sql,"
                + "result_json AS \"resultJson\",trace_id AS \"traceId\",feedback,created_at AS \"createdAt\" "
                + "FROM chat_message WHERE session_id=? ORDER BY id", sessionId);
    }

    public void feedback(long messageId, int feedback) {
        CurrentUser user = AuthContext.current();
        if (feedback < -1 || feedback > 1) {
            throw ApiException.badRequest("反馈值只能为 -1、0、1");
        }
        int changed = jdbc.update("UPDATE chat_message SET feedback=? WHERE id=? AND session_id IN "
                + "(SELECT id FROM chat_session WHERE user_id=?)", feedback, messageId, user.id());
        if (changed == 0) {
            throw ApiException.notFound("消息不存在或无权反馈");
        }
        jdbc.update("INSERT INTO feature_feedback(user_id,feature,rating,comment) VALUES(?,?,?,?)", user.id(),
                "CHAT_ANSWER", feedback > 0 ? 5 : feedback < 0 ? 1 : 3, "messageId=" + messageId);
    }

    private String createSession(CurrentUser user, String title) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chat_session(id,user_id,title) VALUES(?,?,?)", id, user.id(),
                title.substring(0, Math.min(200, title.length())));
        return id;
    }

    private void requireSessionAccess(String sessionId, CurrentUser user) {
        List<Long> owners = jdbc.query("SELECT user_id FROM chat_session WHERE id=?", (rs, rowNum) -> rs.getLong(1),
                sessionId);
        if (owners.isEmpty()) {
            throw ApiException.notFound("会话不存在");
        }
        if (!user.isAdmin() && !owners.get(0).equals(user.id())) {
            throw ApiException.forbidden("无权访问其他用户的会话");
        }
    }

    private String contextualQuestion(String sessionId, String question) {
        List<String> previous = jdbc.query("SELECT content FROM chat_message WHERE session_id=? AND role='USER' "
                + "ORDER BY id DESC LIMIT 2", (rs, rowNum) -> rs.getString(1), sessionId);
        if (previous.isEmpty() || question.length() > 30 || !question.matches(".*(?:那|呢|环比|同比|再|按|换成|其中).*")) {
            return question;
        }
        return "上一轮问题：" + previous.get(previous.size() - 1) + "；当前追问：" + question;
    }

    private void insertUserMessage(String sessionId, String question) {
        jdbc.update("INSERT INTO chat_message(session_id,role,content) VALUES(?,'USER',?)", sessionId, question);
    }

    private Long insertAssistantMessage(String sessionId, String answer, QueryExecutionService.QueryResult result) {
        try {
            KeyHolder keys = new GeneratedKeyHolder();
            String json = objectMapper.writeValueAsString(result);
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement("INSERT INTO chat_message(session_id,role,content,"
                        + "sql_text,result_json,trace_id) VALUES(?,'ASSISTANT',?,?,?,?)", new String[] { "id" });
                ps.setString(1, sessionId);
                ps.setString(2, answer);
                ps.setString(3, result.sql());
                ps.setString(4, json);
                ps.setString(5, result.traceId());
                return ps;
            }, keys);
            return keys.getKey().longValue();
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("结果持久化失败", ex);
        }
    }

    private Map<String, String> model(PlanResult plan) {
        return Map.of("provider", plan.provider(), "name", plan.modelName(), "mode", plan.mode());
    }

    private String narrative(PlanResult plan, QueryExecutionService.QueryResult result) {
        StringBuilder answer = new StringBuilder(plan.answer() == null ? "分析已完成。" : plan.answer());
        answer.append("\n\n本次查询返回 ").append(result.rowCount()).append(" 行");
        if (!result.rows().isEmpty() && result.columns().size() == 1 && result.rows().get(0).size() == 1) {
            answer.append("，结果为 ").append(result.rows().get(0).get(0));
        }
        else if (!result.rows().isEmpty() && result.columns().size() >= 2) {
            answer.append("。首个分组为 ").append(result.rows().get(0).get(0)).append("，")
                    .append(result.columns().get(1)).append(" 为 ").append(result.rows().get(0).get(1));
        }
        if (result.totalRows() > result.rowCount()) {
            answer.append("。结果已达到安全上限，仅展示前 ").append(result.rowCount()).append(" 行，请勿将样本当作完整总体");
        }
        answer.append("。完整 SQL、执行轨迹和原始表格均可在下方复核。");
        return answer.toString();
    }

    public record ChatAnswer(String sessionId, Long messageId, String traceId, String answer, String sql,
            List<String> columns, List<List<Object>> rows, int rowCount, int totalRows,
            QueryExecutionService.ChartSpec chart, List<PlanStep> steps, Map<String, String> model, double confidence,
            long executionMs, boolean requiresReview) {
    }
}
