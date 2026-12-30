/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.semantic;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.domain.DomainService;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Versioned semantic definitions and deterministic, allow-listed SQL compilation. */
@Service
public class SemanticService {

    private static final Set<String> SUPPORTED_DIMENSIONS = Set.of("region", "channel", "status", "payment_method",
            "salesperson", "currency", "customer_id");

    private static final Set<String> SUPPORTED_DATE_COLUMNS = Set.of("order_date");

    private final JdbcTemplate jdbc;

    private final QueryExecutionService queries;

    private final QueryGuard guard;

    private final DomainService domains;

    public SemanticService(JdbcTemplate jdbc, QueryExecutionService queries, QueryGuard guard, DomainService domains) {
        this.jdbc = jdbc;
        this.queries = queries;
        this.guard = guard;
        this.domains = domains;
    }

    public PageResponse<SemanticView> list(int page, int size, String rawDomainCode) {
        PageRequest request = PageRequest.of(page, size);
        List<String> accessible = domains.accessibleDomainCodes();
        if (accessible != null && accessible.isEmpty()) {
            return PageResponse.of(List.of(), request, 0);
        }
        StringBuilder where = new StringBuilder();
        List<Object> arguments = new ArrayList<>();
        if (rawDomainCode != null && !rawDomainCode.isBlank()) {
            DomainService.DomainView domain = domains.requireDomainRead(rawDomainCode);
            where.append(" WHERE domain_code=?");
            arguments.add(domain.code());
        }
        else if (accessible != null) {
            where.append(" WHERE domain_code IN (").append(String.join(",", accessible.stream().map(v -> "?").toList()))
                    .append(")");
            arguments.addAll(accessible);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM semantic_view" + where, Long.class, arguments.toArray());
        arguments.add(request.size());
        arguments.add(request.offset());
        List<SemanticView> items = jdbc.query(viewSelect() + where + " ORDER BY code LIMIT ? OFFSET ?", this::viewRow,
                arguments.toArray());
        return PageResponse.of(items, request, total == null ? 0 : total);
    }

    @Transactional
    public SemanticView create(ViewRequest request) {
        CurrentUser user = AuthContext.requireAnalyst();
        ValidatedDefinition definition = validate(request);
        domains.requireDomainWrite(definition.domainCode());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO semantic_view(code,name,domain_code,"
                    + "description,metric_code,metric_expression,date_column,dimension_whitelist,owner,enabled,version) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,1)", new String[] { "id" });
            ps.setString(1, definition.code());
            ps.setString(2, definition.name());
            ps.setString(3, definition.domainCode());
            ps.setString(4, definition.description());
            ps.setString(5, definition.metricCode());
            ps.setString(6, definition.metricExpression());
            ps.setString(7, definition.dateColumn());
            ps.setString(8, String.join(",", definition.dimensions()));
            ps.setString(9, user.username());
            ps.setBoolean(10, definition.enabled());
            return ps;
        }, keys);
        return load(keys.getKey().longValue());
    }

    @Transactional
    public SemanticView update(long id, ViewRequest request) {
        AuthContext.requireAnalyst();
        SemanticView previous = load(id);
        domains.requireDomainWrite(previous.domainCode());
        ValidatedDefinition definition = validate(request);
        domains.requireDomainWrite(definition.domainCode());
        jdbc.update("UPDATE semantic_view SET code=?,name=?,domain_code=?,description=?,metric_code=?,"
                + "metric_expression=?,date_column=?,dimension_whitelist=?,enabled=?,version=version+1,"
                + "updated_at=CURRENT_TIMESTAMP WHERE id=?", definition.code(), definition.name(), definition.domainCode(),
                definition.description(), definition.metricCode(), definition.metricExpression(), definition.dateColumn(),
                String.join(",", definition.dimensions()), definition.enabled(), id);
        return load(id);
    }

    @Transactional
    public void delete(long id) {
        AuthContext.requireAnalyst();
        SemanticView view = load(id);
        domains.requireDomainManage(view.domainCode());
        jdbc.update("DELETE FROM semantic_view WHERE id=?", id);
    }

    public Compilation compile(CompileRequest request) {
        CurrentUser user = AuthContext.current();
        SemanticView view = selectForCompile(request);
        domains.requireDomainRead(view.domainCode());
        if (!view.enabled()) {
            throw ApiException.badRequest("语义视图已停用");
        }
        if (request.metricCode() == null || !view.metricCode().equals(request.metricCode().trim())) {
            throw ApiException.badRequest("指标不在该语义视图的允许列表中: " + request.metricCode());
        }
        String dimension = normalizeDimension(request.dimension());
        if (dimension != null && !view.allowedDimensions().contains(dimension)) {
            throw ApiException.badRequest("维度不在该语义视图的允许列表中: " + dimension);
        }
        validateDates(request.startDate(), request.endDate());
        int limit = request.limit() == null ? 100 : request.limit();
        if (limit < 1 || limit > QueryGuard.MAX_ROWS) {
            throw ApiException.badRequest("行数上限必须在 1 到 1000 之间");
        }
        StringBuilder sql = new StringBuilder("SELECT ");
        if (dimension != null) {
            sql.append(dimension).append(" AS dimension_value, ");
        }
        sql.append(view.metricExpression()).append(" AS metric_value FROM sales_order");
        List<String> predicates = new ArrayList<>();
        if (request.startDate() != null) {
            predicates.add(view.dateColumn() + " >= DATE '" + request.startDate() + "'");
        }
        if (request.endDate() != null) {
            predicates.add(view.dateColumn() + " <= DATE '" + request.endDate() + "'");
        }
        if (!predicates.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", predicates));
        }
        if (dimension != null) {
            sql.append(" GROUP BY ").append(dimension).append(" ORDER BY metric_value DESC");
        }
        String compiled = sql.toString();
        guard.inspect(compiled);
        String guarded = guard.applyPolicy(compiled, user, limit);
        List<String> assumptions = new ArrayList<>();
        assumptions.add("基础表固定为 sales_order；指标表达式、日期列和维度均来自服务端语义视图白名单");
        assumptions.add("SQL 已通过 QueryGuard；执行时使用只读连接、区域 RLS、超时和最多 " + limit + " 行限制");
        assumptions.add(request.startDate() == null && request.endDate() == null ? "未指定日期过滤，使用全部业务日期"
                : "日期过滤采用闭区间，日期列=" + view.dateColumn());
        if (dimension == null) {
            assumptions.add("未指定维度，返回一个全局聚合值");
        }
        String definition = view.description() == null || view.description().isBlank()
                ? view.name() + "（" + view.metricCode() + "）= " + view.metricExpression() : view.description();
        String explanation = "按语义视图 " + view.code() + " v" + view.version() + " 计算 " + view.name() + "；口径为 "
                + view.metricExpression() + (dimension == null ? "，不按维度拆分。" : "，按 " + dimension + " 分组。")
                + "结果受当前用户区域权限约束。";
        return new Compilation(view.id(), view.code(), view.name(), view.domainCode(), view.version(), view.owner(),
                view.enabled(), compiled, guarded, dimension, view.metricCode(), view.metricExpression(), definition,
                explanation, view.dateColumn(), request.startDate(), request.endDate(), limit, List.copyOf(assumptions));
    }

    public QueryResponse query(CompileRequest request) {
        CurrentUser user = AuthContext.current();
        Compilation compilation = compile(request);
        QueryExecutionService.QueryResult result = queries.execute(compilation.sql(), user,
                "语义查询 " + compilation.viewCode() + " v" + compilation.version(), "LOCAL_SEMANTIC",
                compilation.limit());
        return new QueryResponse(compilation, result);
    }

    private SemanticView selectForCompile(CompileRequest request) {
        if (request == null) {
            throw ApiException.badRequest("viewId 与 viewCode 必须至少提供一个");
        }
        boolean hasId = request.viewId() != null;
        boolean hasCode = request.viewCode() != null && !request.viewCode().isBlank();
        if (!hasId && !hasCode) {
            throw ApiException.badRequest("viewId 与 viewCode 必须至少提供一个");
        }
        if (hasId) {
            SemanticView selected = load(request.viewId());
            if (hasCode && !selected.code().equals(request.viewCode().trim())) {
                throw ApiException.badRequest("viewId 与 viewCode 不匹配");
            }
            return selected;
        }
        List<SemanticView> views = jdbc.query(viewSelect() + " WHERE code=?", this::viewRow, request.viewCode().trim());
        if (views.isEmpty()) {
            throw ApiException.notFound("语义视图不存在");
        }
        return views.get(0);
    }

    private SemanticView load(long id) {
        List<SemanticView> views = jdbc.query(viewSelect() + " WHERE id=?", this::viewRow, id);
        if (views.isEmpty()) {
            throw ApiException.notFound("语义视图不存在");
        }
        domains.requireDomainRead(views.get(0).domainCode());
        return views.get(0);
    }

    private ValidatedDefinition validate(ViewRequest request) {
        if (request == null) {
            throw ApiException.badRequest("语义视图不能为空");
        }
        String code = identifier(request.code(), "视图编码", 80);
        String name = text(request.name(), "业务名称", 160);
        String domainCode = DomainService.domainCode(request.domainCode());
        String description = length(request.description(), "自然语言口径", 2000);
        String metricCode = identifier(request.metricCode(), "指标编码", 80).toLowerCase(Locale.ROOT);
        String expression = text(request.metricExpression(), "指标表达式", 1000);
        if (expression.contains(";") || expression.contains("'") || expression.contains("\"")) {
            throw ApiException.badRequest("指标表达式不允许分号或字符串/引用标识符");
        }
        String dateColumn = identifier(request.dateColumn(), "日期列", 80).toLowerCase(Locale.ROOT);
        if (!SUPPORTED_DATE_COLUMNS.contains(dateColumn)) {
            throw ApiException.badRequest("日期列不在物理字段白名单中");
        }
        LinkedHashSet<String> dimensions = new LinkedHashSet<>();
        if (request.allowedDimensions() != null) {
            for (String raw : request.allowedDimensions()) {
                String dimension = normalizeDimension(raw);
                if (dimension == null || !SUPPORTED_DIMENSIONS.contains(dimension)) {
                    throw ApiException.badRequest("维度不在物理字段白名单中: " + raw);
                }
                dimensions.add(dimension);
            }
        }
        // The stored expression is never accepted from a compile request. Validate it
        // once at authoring time and again as part of every generated SELECT.
        guard.inspect("SELECT " + expression + " AS metric_value FROM sales_order");
        return new ValidatedDefinition(code, name, domainCode, description, metricCode, expression, dateColumn,
                List.copyOf(dimensions), request.enabled() == null || request.enabled());
    }

    private static String normalizeDimension(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static void validateDates(LocalDate start, LocalDate end) {
        if (start != null && end != null) {
            if (start.isAfter(end)) {
                throw ApiException.badRequest("开始日期不能晚于结束日期");
            }
            if (ChronoUnit.DAYS.between(start, end) > 3660) {
                throw ApiException.badRequest("单次语义查询日期跨度不能超过 3660 天");
            }
        }
    }

    private static String identifier(String value, String label, int max) {
        String result = text(value, label, max);
        if (!result.matches("[A-Za-z][A-Za-z0-9_]{0," + (max - 1) + "}")) {
            throw ApiException.badRequest(label + "仅允许字母、数字、下划线且须以字母开头");
        }
        return result;
    }

    private static String text(String value, String label, int max) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw ApiException.badRequest(label + "不能为空且最多 " + max + " 字符");
        }
        return value.strip();
    }

    private static String length(String value, String label, int max) {
        if (value != null && value.length() > max) {
            throw ApiException.badRequest(label + "最多 " + max + " 字符");
        }
        return value;
    }

    private String viewSelect() {
        return "SELECT id,code,name,domain_code,description,metric_code,metric_expression,date_column,"
                + "dimension_whitelist,owner,enabled,version,created_at,updated_at FROM semantic_view";
    }

    private SemanticView viewRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        String whitelist = rs.getString("dimension_whitelist");
        List<String> dimensions = whitelist == null || whitelist.isBlank() ? List.of()
                : List.of(whitelist.split(","));
        return new SemanticView(rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("domain_code"), rs.getString("description"), rs.getString("metric_code"),
                rs.getString("metric_expression"), rs.getString("date_column"), dimensions, rs.getString("owner"),
                rs.getBoolean("enabled"), rs.getInt("version"), time(rs.getTimestamp("created_at")),
                time(rs.getTimestamp("updated_at")));
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record ValidatedDefinition(String code, String name, String domainCode, String description,
            String metricCode, String metricExpression, String dateColumn, List<String> dimensions, boolean enabled) {
    }

    public record ViewRequest(String code, String name, String domainCode, String description, String metricCode,
            String metricExpression, String dateColumn, List<String> allowedDimensions, Boolean enabled) {
    }

    public record CompileRequest(Long viewId, String viewCode, String metricCode, String dimension, LocalDate startDate,
            LocalDate endDate, Integer limit) {
    }

    public record SemanticView(Long id, String code, String name, String domainCode, String description,
            String metricCode, String metricExpression, String dateColumn, List<String> allowedDimensions, String owner,
            boolean enabled, int version, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record Compilation(Long viewId, String viewCode, String viewName, String domainCode, int version,
            String owner, boolean enabled, String sql, String guardedSql, String dimension, String metricCode,
            String metricExpression, String definition, String explanation, String dateColumn, LocalDate startDate,
            LocalDate endDate, int limit, List<String> assumptions) {
    }

    public record QueryResponse(Compilation semantic, QueryExecutionService.QueryResult query) {
    }
}
