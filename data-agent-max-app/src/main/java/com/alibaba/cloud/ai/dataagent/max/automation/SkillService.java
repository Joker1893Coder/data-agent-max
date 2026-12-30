/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.ai.LocalPlanner;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SkillService {

    private static final Logger log = LoggerFactory.getLogger(SkillService.class);

    private static final int QUERY_ROW_LIMIT = 200;

    private static final int EVIDENCE_ROW_LIMIT = 50;

    private static final int EVIDENCE_COLUMN_LIMIT = 30;

    private final JdbcTemplate jdbc;

    private final LocalPlanner planner;

    private final QueryExecutionService queries;

    private final ObjectMapper objectMapper;

    private final AutomationAccess access;

    private final NotificationService notifications;

    public SkillService(JdbcTemplate jdbc, LocalPlanner planner, QueryExecutionService queries,
            ObjectMapper objectMapper, AutomationAccess access, NotificationService notifications) {
        this.jdbc = jdbc;
        this.planner = planner;
        this.queries = queries;
        this.objectMapper = objectMapper;
        this.access = access;
        this.notifications = notifications;
    }

    public PageResponse<SkillView> list(Integer page, Integer size) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        String ownerFilter = user.isAdmin() ? "" : " WHERE s.owner_id=" + user.id();
        Long totalValue = jdbc.queryForObject("SELECT COUNT(*) FROM skill s" + ownerFilter, Long.class);
        List<SkillRecord> records = jdbc.query(selectSkill() + ownerFilter
                + " ORDER BY s.created_at DESC,s.id DESC LIMIT ? OFFSET ?", this::mapSkill, request.size(),
                request.offset());
        return PageResponse.of(records.stream().map(this::view).toList(), request, totalValue == null ? 0 : totalValue);
    }

    public SkillView create(SkillInput input) {
        CurrentUser user = AuthContext.current();
        ValidatedInput valid = validate(input);
        access.requireDomain(valid.domainCode(), user);
        LocalDateTime nextRun = valid.enabled() ? LocalDateTime.now().plusSeconds(valid.intervalSeconds()) : null;
        try {
            long id = insert("INSERT INTO skill(code,name,skill_type,definition_json,owner_id,domain_code,"
                    + "interval_seconds,enabled,published,next_run_at) VALUES(?,?,?,?,?,?,?,?,FALSE,?)",
                    valid.code(), valid.name(), valid.skillType(), json(valid.definition()), user.id(),
                    valid.domainCode(), valid.intervalSeconds(), valid.enabled(), timestamp(nextRun));
            return view(find(id));
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("技能编码已存在");
        }
    }

    @Transactional
    public SkillView update(long id, SkillInput input) {
        CurrentUser user = AuthContext.current();
        SkillRecord current = requireOwned(id, user);
        ValidatedInput valid = validate(input);
        access.requireDomain(valid.domainCode(), user);
        boolean contentChanged = !current.code().equals(valid.code()) || !current.name().equals(valid.name())
                || !current.skillType().equals(valid.skillType()) || !current.domainCode().equals(valid.domainCode())
                || current.intervalSeconds() != valid.intervalSeconds()
                || !parseDefinition(current.definitionJson()).equals(valid.definition());
        boolean enabled = valid.enabled();
        boolean published = contentChanged ? false : current.published();
        LocalDateTime nextRun = current.nextRunAt();
        if (contentChanged || !enabled) {
            nextRun = null;
        }
        else if (enabled && !current.enabled() && published) {
            nextRun = LocalDateTime.now().plusSeconds(valid.intervalSeconds());
        }
        else if (enabled && published && nextRun == null) {
            nextRun = LocalDateTime.now().plusSeconds(valid.intervalSeconds());
        }
        try {
            jdbc.update("UPDATE skill SET code=?,name=?,skill_type=?,definition_json=?,domain_code=?,"
                    + "interval_seconds=?,enabled=?,published=?,next_run_at=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    valid.code(), valid.name(), valid.skillType(), json(valid.definition()), valid.domainCode(),
                    valid.intervalSeconds(), enabled, published, timestamp(nextRun), id);
        }
        catch (DuplicateKeyException exception) {
            throw ApiException.badRequest("技能编码已存在");
        }
        if (contentChanged) {
            jdbc.update("UPDATE skill_approval SET status='CANCELLED',reason=?,decided_at=CURRENT_TIMESTAMP "
                    + "WHERE skill_id=? AND status='PENDING'", "技能内容已编辑，原审批已失效", id);
        }
        return view(find(id));
    }

    @Transactional
    public void delete(long id) {
        SkillRecord skill = requireOwned(id, AuthContext.current());
        jdbc.update("DELETE FROM notification_delivery WHERE skill_run_id IN "
                + "(SELECT id FROM skill_run WHERE skill_id=?)", skill.id());
        jdbc.update("DELETE FROM skill_run WHERE skill_id=?", skill.id());
        jdbc.update("DELETE FROM skill_approval WHERE skill_id=?", skill.id());
        jdbc.update("DELETE FROM skill WHERE id=?", skill.id());
    }

    @Transactional
    public ApprovalView publish(long id) {
        CurrentUser user = AuthContext.current();
        SkillRecord skill = requireOwned(id, user);
        if (skill.published()) {
            ApprovalView approved = latestApproval(id, "APPROVED");
            if (approved != null) {
                return approved;
            }
            throw ApiException.badRequest("技能已经发布，无需重复审批");
        }
        ApprovalView pending = latestApproval(id, "PENDING");
        if (pending != null) {
            return pending;
        }
        long approvalId = insert("INSERT INTO skill_approval(skill_id,requested_by,status) VALUES(?,?,'PENDING')",
                id, user.id());
        return approval(approvalId);
    }

    public PageResponse<ApprovalView> approvals(Integer page, Integer size) {
        requireApprover();
        PageRequest request = PageRequest.of(page, size);
        Long totalValue = jdbc.queryForObject("SELECT COUNT(*) FROM skill_approval", Long.class);
        List<ApprovalView> items = jdbc.query(approvalSelect()
                + " ORDER BY a.created_at DESC,a.id DESC LIMIT ? OFFSET ?", this::mapApproval, request.size(),
                request.offset());
        return PageResponse.of(items, request, totalValue == null ? 0 : totalValue);
    }

    @Transactional
    public ApprovalView approve(long approvalId, String reason) {
        CurrentUser approver = requireApprover();
        ApprovalRecord approval = pendingApproval(approvalId);
        if (approval.requestedBy() == approver.id()) {
            throw ApiException.forbidden("审批人不能批准自己提交的发布请求");
        }
        int changed = jdbc.update("UPDATE skill_approval SET status='APPROVED',approver_id=?,reason=?,"
                + "decided_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'", approver.id(),
                decisionReason(reason, "审批通过"), approvalId);
        if (changed != 1) {
            throw ApiException.badRequest("审批状态已变化，请刷新后重试");
        }
        SkillRecord skill = find(approval.skillId());
        LocalDateTime nextRun = skill.enabled() ? LocalDateTime.now().plusSeconds(skill.intervalSeconds()) : null;
        jdbc.update("UPDATE skill SET published=TRUE,next_run_at=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                timestamp(nextRun), skill.id());
        return approval(approvalId);
    }

    @Transactional
    public ApprovalView reject(long approvalId, String reason) {
        CurrentUser approver = requireApprover();
        ApprovalRecord approval = pendingApproval(approvalId);
        if (approval.requestedBy() == approver.id()) {
            throw ApiException.forbidden("审批人不能处理自己提交的发布请求");
        }
        int changed = jdbc.update("UPDATE skill_approval SET status='REJECTED',approver_id=?,reason=?,"
                + "decided_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'", approver.id(),
                decisionReason(reason, "审批拒绝"), approvalId);
        if (changed != 1) {
            throw ApiException.badRequest("审批状态已变化，请刷新后重试");
        }
        jdbc.update("UPDATE skill SET published=FALSE,next_run_at=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                approval.skillId());
        return approval(approvalId);
    }

    public SkillRunView run(long id) {
        CurrentUser trigger = AuthContext.current();
        SkillRecord skill = requireOwned(id, trigger);
        return executeNewRun(skill, "MANUAL", trigger.id(), null);
    }

    public SkillRunView rerun(long runId) {
        CurrentUser trigger = AuthContext.current();
        RunRecord source = findRun(runId);
        SkillRecord skill = requireOwned(source.skillId(), trigger);
        if (!"FAILED".equals(source.status())) {
            throw ApiException.badRequest("只有 FAILED 运行可以重跑");
        }
        return executeNewRun(skill, "RERUN", trigger.id(), source.id());
    }

    public PageResponse<SkillRunView> runs(long skillId, Integer page, Integer size) {
        requireOwned(skillId, AuthContext.current());
        PageRequest request = PageRequest.of(page, size);
        Long totalValue = jdbc.queryForObject("SELECT COUNT(*) FROM skill_run WHERE skill_id=?", Long.class, skillId);
        List<SkillRunView> items = jdbc.query("SELECT id,skill_id,trigger_type,trigger_user_id,status,summary,"
                + "evidence_json,error_message,started_at,finished_at FROM skill_run WHERE skill_id=? "
                + "ORDER BY started_at DESC,id DESC LIMIT ? OFFSET ?", this::mapRun, skillId, request.size(),
                request.offset());
        return PageResponse.of(items, request, totalValue == null ? 0 : totalValue);
    }

    List<ScheduledSkill> findDue(int limit) {
        return jdbc.query("SELECT id,interval_seconds,next_run_at FROM skill WHERE enabled=TRUE AND published=TRUE "
                + "AND next_run_at IS NOT NULL AND next_run_at<=CURRENT_TIMESTAMP ORDER BY next_run_at,id LIMIT ?",
                (rs, rowNum) -> new ScheduledSkill(rs.getLong("id"), rs.getInt("interval_seconds"),
                        rs.getTimestamp("next_run_at").toLocalDateTime()), Math.max(1, Math.min(200, limit)));
    }

    boolean claimScheduled(ScheduledSkill candidate) {
        LocalDateTime next = LocalDateTime.now().plusSeconds(candidate.intervalSeconds());
        return jdbc.update("UPDATE skill SET next_run_at=?,updated_at=CURRENT_TIMESTAMP WHERE id=? "
                + "AND enabled=TRUE AND published=TRUE AND interval_seconds=? AND next_run_at=?",
                timestamp(next), candidate.id(), candidate.intervalSeconds(), timestamp(candidate.nextRunAt())) == 1;
    }

    SkillRunView runScheduled(long id) {
        SkillRecord skill = find(id);
        if (!skill.enabled() || !skill.published()) {
            return null;
        }
        return executeNewRun(skill, "SCHEDULED", skill.ownerId(), null);
    }

    private SkillRunView executeNewRun(SkillRecord skill, String triggerType, long triggerUserId, Long rerunOf) {
        long runId = insert("INSERT INTO skill_run(skill_id,trigger_type,trigger_user_id,status) VALUES(?,?,?,'RUNNING')",
                skill.id(), triggerType, triggerUserId);
        try {
            CurrentUser owner = access.enabledUser(skill.ownerId());
            access.requireDomain(skill.domainCode(), owner);
            return access.asUser(owner, () -> executeQuery(runId, skill, triggerType, triggerUserId, rerunOf, owner));
        }
        catch (RuntimeException exception) {
            String message = AutomationAccess.safeError(exception);
            jdbc.update("UPDATE skill_run SET status='FAILED',error_message=?,finished_at=CURRENT_TIMESTAMP WHERE id=?",
                    message, runId);
            return runView(runId);
        }
    }

    private SkillRunView executeQuery(long runId, SkillRecord skill, String triggerType, long triggerUserId,
            Long rerunOf, CurrentUser owner) {
        String question = question(skill.definitionJson(), skill.skillType());
        PlanResult plan = planner.plan(question, null);
        if (plan == null || plan.confidence() <= 0.05) {
            String message = plan == null ? "本地规划器未返回执行计划" : plan.answer();
            throw ApiException.badRequest(AutomationAccess.safeText(message, 500, "技能问题需要进一步明确"));
        }
        QueryExecutionService.QueryResult result = queries.execute(plan.sql(), owner, question, plan.provider(),
                QUERY_ROW_LIMIT);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("skillId", skill.id());
        evidence.put("runId", runId);
        evidence.put("ownerId", owner.id());
        evidence.put("triggerUserId", triggerUserId);
        evidence.put("triggerType", triggerType);
        if (rerunOf != null) {
            evidence.put("rerunOfRunId", rerunOf);
        }
        evidence.put("domainCode", skill.domainCode());
        evidence.put("question", question);
        evidence.put("analysisMode", "DETERMINISTIC_LOCAL_READ_ONLY");
        evidence.put("planner", Map.of("provider", plan.provider(), "model", plan.modelName(), "mode", plan.mode(),
                "confidence", plan.confidence()));
        evidence.put("steps", plan.steps());
        evidence.put("sql", result.sql());
        evidence.put("traceId", result.traceId());
        evidence.put("columns", result.columns().stream().limit(EVIDENCE_COLUMN_LIMIT).toList());
        evidence.put("rows", evidenceRows(result.rows()));
        evidence.put("rowCount", result.rowCount());
        evidence.put("totalRows", result.totalRows());
        evidence.put("queryTruncated", result.totalRows() > result.rowCount());
        evidence.put("evidenceTruncated", result.rowCount() > EVIDENCE_ROW_LIMIT
                || result.columns().size() > EVIDENCE_COLUMN_LIMIT);
        String summary = AutomationAccess.safeText(plan.answer(), 1500, "本地只读分析已完成")
                + "；Trace " + result.traceId() + "，返回 " + result.rowCount() + " 行。";
        jdbc.update("UPDATE skill_run SET status='SUCCEEDED',summary=?,evidence_json=?,error_message=NULL,"
                + "finished_at=CURRENT_TIMESTAMP WHERE id=?", summary, json(evidence), runId);
        try {
            notifications.notifySuccessfulRun(owner, runId, notificationChannelIds(skill.definitionJson()), summary);
        }
        catch (RuntimeException notificationError) {
            log.warn("Skill notification failed without changing successful run {}: {}", runId,
                    AutomationAccess.safeError(notificationError));
        }
        return runView(runId);
    }

    private List<Long> notificationChannelIds(String definitionJson) {
        Object value = parseDefinition(definitionJson).get("notificationChannelIds");
        if (!(value instanceof Iterable<?> values)) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        for (Object item : values) {
            if (item instanceof Number number) {
                long id = number.longValue();
                if (id > 0) {
                    ids.add(id);
                }
            }
        }
        return List.copyOf(ids);
    }

    private ValidatedInput validate(SkillInput input) {
        if (input == null) {
            throw ApiException.badRequest("技能请求不能为空");
        }
        String code = required(input.code(), 80, "技能编码");
        if (!code.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}")) {
            throw ApiException.badRequest("技能编码只能包含字母、数字、下划线和连字符");
        }
        String name = required(input.name(), 160, "技能名称");
        String type = required(input.skillType(), 40, "技能类型").toUpperCase(Locale.ROOT);
        if (!List.of("QUERY", "ANALYSIS", "REPORT").contains(type)) {
            throw ApiException.badRequest("技能类型仅支持 QUERY、ANALYSIS、REPORT");
        }
        String domain = input.domainCode() == null || input.domainCode().isBlank() ? "GLOBAL"
                : input.domainCode().trim();
        if (!domain.matches("[A-Za-z0-9_-]{1,80}")) {
            throw ApiException.badRequest("数据域编码格式不正确");
        }
        int interval = input.intervalSeconds() == null ? 3600 : input.intervalSeconds();
        if (interval < 10 || interval > 604800) {
            throw ApiException.badRequest("调度间隔必须在 10 到 604800 秒之间");
        }
        Map<String, Object> definition = input.definition() == null ? Map.of() : input.definition();
        rejectSqlDefinitions(definition);
        validateNotificationIds(definition.get("notificationChannelIds"));
        String definitionJson = json(definition);
        if (question(definitionJson, type).isBlank()) {
            throw ApiException.badRequest("definition 必须包含自然语言 question；自动技能不接收 SQL");
        }
        return new ValidatedInput(code, name, type, parseDefinition(definitionJson), domain, interval,
                Boolean.TRUE.equals(input.enabled()));
    }

    private void validateNotificationIds(Object value) {
        if (value == null) {
            return;
        }
        if (!(value instanceof List<?> values) || values.size() > 20) {
            throw ApiException.badRequest("notificationChannelIds 必须是最多 20 项的渠道 ID 数组");
        }
        for (Object item : values) {
            if (!(item instanceof Number number) || number.longValue() <= 0
                    || number.doubleValue() != Math.floor(number.doubleValue())) {
                throw ApiException.badRequest("notificationChannelIds 只能包含正整数渠道 ID");
            }
        }
    }

    private void rejectSqlDefinitions(Object value) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT);
                if (List.of("sql", "sqltext", "sql_text", "querysql", "query_sql").contains(key)) {
                    throw ApiException.badRequest("自动技能不接收 SQL，请提供自然语言 question");
                }
                rejectSqlDefinitions(entry.getValue());
            }
        }
        else if (value instanceof Iterable<?> values) {
            values.forEach(this::rejectSqlDefinitions);
        }
    }

    private String question(String definitionJson, String skillType) {
        Map<String, Object> definition = parseDefinition(definitionJson);
        String direct = text(definition.get("question"));
        if (!direct.isBlank()) {
            return boundedQuestion(direct);
        }
        if (definition.get("query") instanceof String query) {
            return boundedQuestion(query.trim());
        }
        List<String> sections = new ArrayList<>(List.of("query", "analysis", "report"));
        sections.add(skillType.toLowerCase(Locale.ROOT));
        for (String section : sections) {
            if (definition.get(section) instanceof Map<?, ?> nested) {
                String question = text(nested.get("question"));
                if (!question.isBlank()) {
                    return boundedQuestion(question);
                }
            }
        }
        return "";
    }

    private static String boundedQuestion(String value) {
        if (value.length() > 2000) {
            throw ApiException.badRequest("技能问题不能超过 2000 字符");
        }
        return value;
    }

    private SkillRecord requireOwned(long id, CurrentUser user) {
        SkillRecord skill = find(id);
        if (!user.isAdmin() && skill.ownerId() != user.id()) {
            throw ApiException.forbidden("无权访问其他用户的技能");
        }
        return skill;
    }

    private CurrentUser requireApprover() {
        CurrentUser user = AuthContext.current();
        if (!user.isAdmin()) {
            throw ApiException.forbidden("只有 ADMIN 可以处理技能发布审批");
        }
        return user;
    }

    private ApprovalRecord pendingApproval(long id) {
        List<ApprovalRecord> found = jdbc.query("SELECT id,skill_id,requested_by,status FROM skill_approval WHERE id=?",
                (rs, rowNum) -> new ApprovalRecord(rs.getLong("id"), rs.getLong("skill_id"),
                        rs.getLong("requested_by"), rs.getString("status")), id);
        if (found.isEmpty()) {
            throw ApiException.notFound("审批请求不存在");
        }
        if (!"PENDING".equals(found.get(0).status())) {
            throw ApiException.badRequest("审批请求已处理或已失效");
        }
        return found.get(0);
    }

    private ApprovalView latestApproval(long skillId, String status) {
        List<ApprovalView> found = jdbc.query(approvalSelect() + " WHERE a.skill_id=? AND a.status=? "
                + "ORDER BY a.created_at DESC,a.id DESC LIMIT 1", this::mapApproval, skillId, status);
        return found.isEmpty() ? null : found.get(0);
    }

    private ApprovalView approval(long id) {
        List<ApprovalView> found = jdbc.query(approvalSelect() + " WHERE a.id=?", this::mapApproval, id);
        if (found.isEmpty()) {
            throw ApiException.notFound("审批请求不存在");
        }
        return found.get(0);
    }

    private SkillRecord find(long id) {
        List<SkillRecord> found = jdbc.query(selectSkill() + " WHERE s.id=?", this::mapSkill, id);
        if (found.isEmpty()) {
            throw ApiException.notFound("技能不存在");
        }
        return found.get(0);
    }

    private SkillView view(SkillRecord skill) {
        String latestStatus = skill.published() ? "PUBLISHED" : latestStatus(skill.id());
        String publicationStatus = skill.published() ? "PUBLISHED" : "PENDING".equals(latestStatus) ? "PENDING" : "DRAFT";
        return new SkillView(skill.id(), skill.code(), skill.name(), skill.skillType(),
                parseDefinition(skill.definitionJson()), skill.ownerId(), skill.domainCode(), skill.intervalSeconds(),
                skill.enabled(), skill.published(), publicationStatus, skill.nextRunAt(), skill.createdAt(),
                skill.updatedAt());
    }

    private String latestStatus(long skillId) {
        List<String> status = jdbc.query("SELECT status FROM skill_approval WHERE skill_id=? "
                + "ORDER BY created_at DESC,id DESC LIMIT 1", (rs, rowNum) -> rs.getString(1), skillId);
        return status.isEmpty() ? "DRAFT" : status.get(0);
    }

    private RunRecord findRun(long id) {
        List<RunRecord> runs = jdbc.query("SELECT id,skill_id,status FROM skill_run WHERE id=?",
                (rs, rowNum) -> new RunRecord(rs.getLong("id"), rs.getLong("skill_id"), rs.getString("status")), id);
        if (runs.isEmpty()) {
            throw ApiException.notFound("技能运行记录不存在");
        }
        return runs.get(0);
    }

    private SkillRunView runView(long id) {
        List<SkillRunView> runs = jdbc.query("SELECT id,skill_id,trigger_type,trigger_user_id,status,summary,"
                + "evidence_json,error_message,started_at,finished_at FROM skill_run WHERE id=?", this::mapRun, id);
        if (runs.isEmpty()) {
            throw ApiException.notFound("技能运行记录不存在");
        }
        return runs.get(0);
    }

    private SkillRunView mapRun(ResultSet rs, int rowNum) throws SQLException {
        return new SkillRunView(rs.getLong("id"), rs.getLong("skill_id"), rs.getString("trigger_type"),
                nullableLong(rs, "trigger_user_id"), rs.getString("status"), rs.getString("summary"),
                parseJson(rs.getString("evidence_json")), rs.getString("error_message"), time(rs, "started_at"),
                time(rs, "finished_at"));
    }

    private ApprovalView mapApproval(ResultSet rs, int rowNum) throws SQLException {
        return new ApprovalView(rs.getLong("id"), rs.getLong("skill_id"), rs.getString("code"), rs.getString("name"),
                rs.getLong("requested_by"), rs.getString("requester_name"), nullableLong(rs, "approver_id"),
                rs.getString("approver_name"), rs.getString("status"), rs.getString("reason"), time(rs, "created_at"),
                time(rs, "decided_at"));
    }

    private SkillRecord mapSkill(ResultSet rs, int rowNum) throws SQLException {
        return new SkillRecord(rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("skill_type"), rs.getString("definition_json"), rs.getLong("owner_id"),
                rs.getString("domain_code"), rs.getInt("interval_seconds"), rs.getBoolean("enabled"),
                rs.getBoolean("published"), time(rs, "next_run_at"), time(rs, "created_at"), time(rs, "updated_at"));
    }

    private long insert(String sql, Object... args) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, new String[] { "id" });
            for (int index = 0; index < args.length; index++) {
                ps.setObject(index + 1, args[index]);
            }
            return ps;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("数据库未返回自动化记录 ID");
        }
        return keys.getKey().longValue();
    }

    private static String selectSkill() {
        return "SELECT s.id,s.code,s.name,s.skill_type,s.definition_json,s.owner_id,s.domain_code,"
                + "s.interval_seconds,s.enabled,s.published,s.next_run_at,s.created_at,s.updated_at FROM skill s";
    }

    private static String approvalSelect() {
        return "SELECT a.id,a.skill_id,s.code,s.name,a.requested_by,requester.display_name AS requester_name,"
                + "a.approver_id,approver.display_name AS approver_name,a.status,a.reason,a.created_at,a.decided_at "
                + "FROM skill_approval a JOIN skill s ON s.id=a.skill_id "
                + "JOIN app_user requester ON requester.id=a.requested_by "
                + "LEFT JOIN app_user approver ON approver.id=a.approver_id";
    }

    private Map<String, Object> parseDefinition(String value) {
        Object parsed = parseJson(value);
        if (parsed instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
            return result;
        }
        return Map.of();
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
            throw new IllegalStateException("自动化 JSON 序列化失败", exception);
        }
    }

    private static List<List<Object>> evidenceRows(List<List<Object>> rows) {
        List<List<Object>> safe = new ArrayList<>();
        for (List<Object> row : rows.stream().limit(EVIDENCE_ROW_LIMIT).toList()) {
            List<Object> safeRow = new ArrayList<>();
            for (Object cell : row.stream().limit(EVIDENCE_COLUMN_LIMIT).toList()) {
                if (cell instanceof CharSequence text && text.length() > 1000) {
                    safeRow.add(text.subSequence(0, 1000).toString());
                }
                else {
                    safeRow.add(cell);
                }
            }
            safe.add(safeRow);
        }
        return safe;
    }

    private static String required(String value, int max, String label) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > max) {
            throw ApiException.badRequest(label + "长度必须在 1 到 " + max + " 字符之间");
        }
        return normalized;
    }

    private static String decisionReason(String reason, String fallback) {
        return AutomationAccess.safeText(reason, 1000, fallback);
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }

    private static Timestamp timestamp(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    public record SkillInput(String code, String name, String skillType, Map<String, Object> definition,
            String domainCode, Integer intervalSeconds, Boolean enabled) {
    }

    public record SkillView(long id, String code, String name, String skillType, Map<String, Object> definition,
            long ownerId, String domainCode, int intervalSeconds, boolean enabled, boolean published,
            String publicationStatus, LocalDateTime nextRunAt, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record SkillRunView(long id, long skillId, String triggerType, Long triggerUserId, String status,
            String summary, Object evidence, String errorMessage, LocalDateTime startedAt, LocalDateTime finishedAt) {
    }

    public record ApprovalView(long id, long skillId, String skillCode, String skillName, long requestedBy,
            String requestedByName, Long approverId, String approverName, String status, String reason,
            LocalDateTime createdAt, LocalDateTime decidedAt) {
    }

    public record ScheduledSkill(long id, int intervalSeconds, LocalDateTime nextRunAt) {
    }

    private record ValidatedInput(String code, String name, String skillType, Map<String, Object> definition,
            String domainCode, int intervalSeconds, boolean enabled) {
    }

    private record SkillRecord(long id, String code, String name, String skillType, String definitionJson, long ownerId,
            String domainCode, int intervalSeconds, boolean enabled, boolean published, LocalDateTime nextRunAt,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    private record ApprovalRecord(long id, long skillId, long requestedBy, String status) {
    }

    private record RunRecord(long id, long skillId, String status) {
    }

}
