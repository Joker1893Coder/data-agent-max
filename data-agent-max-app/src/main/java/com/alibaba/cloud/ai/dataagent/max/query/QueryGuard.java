/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.query;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Component;

/**
 * Defense-in-depth SQL policy. This is intentionally an allow-list rather than a
 * blacklist-only SQL sanitizer. Generated SQL and analyst SQL share this gate.
 */
@Component
public class QueryGuard {

    public static final int MAX_ROWS = 1000;

    private static final Set<String> TABLES = Set.of("customer", "product", "sales_order", "order_item",
            "marketing_campaign", "daily_metric", "semantic_metric", "query_example", "category_sales_daily");

    private static final Pattern TABLE_REFERENCE = Pattern.compile("(?i)\\b(?:from|join)\\s+([a-zA-Z_][a-zA-Z0-9_.]*)");

    private static final Pattern FORBIDDEN = Pattern.compile("(?i)\\b(?:insert|update|delete|drop|alter|truncate|create|merge|grant|revoke|call|copy|attach|execute|commit|rollback|shutdown|prepare)\\b");

    private static final Pattern LIMIT = Pattern.compile("(?i)\\blimit\\s+(\\d+)");

    private static final Pattern CTE = Pattern.compile("(?i)(?:\\bwith|,)\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*as\\s*\\(");

    private static final Set<String> FUNCTIONS = Set.of("sum", "avg", "count", "min", "max", "coalesce", "nullif",
            "round", "floor", "ceil", "abs", "dateadd", "datediff", "date_trunc", "formatdatetime", "year", "month", "day",
            "lower", "upper", "substring", "left", "right", "length", "trim", "replace", "concat", "stddev",
            "stddev_pop", "stddev_samp", "variance", "var_pop", "var_samp", "rank", "dense_rank", "row_number",
            "lag", "lead", "first_value", "last_value", "ntile", "percentile_cont", "percentile_disc");

    public Inspection inspect(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new SqlPolicyException("SQL 不能为空");
        }
        if (sql.length() > 20_000) {
            throw new SqlPolicyException("SQL 超过 20000 字符限制");
        }
        if (sql.indexOf('\0') >= 0 || sql.contains("--") || sql.contains("/*") || sql.contains("*/")) {
            throw new SqlPolicyException("SQL 不允许包含 NUL 或注释");
        }
        String normalized = sql.trim();
        if (normalized.endsWith(";")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        if (normalized.contains(";")) {
            throw new SqlPolicyException("一次只允许执行一条只读查询");
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (!(lower.startsWith("select ") || lower.startsWith("select\n") || lower.startsWith("with "))) {
            throw new SqlPolicyException("只允许 SELECT 或 WITH 只读查询");
        }
        if (FORBIDDEN.matcher(lower).find()) {
            throw new SqlPolicyException("检测到非只读或高风险 SQL 关键字");
        }
        if (lower.matches(".*\\bfor\\s+(?:update|share)\\b.*") || lower.contains("information_schema")
                || lower.contains("pg_catalog") || lower.contains("sys.")) {
            throw new SqlPolicyException("禁止锁行或读取系统元数据");
        }
        if (lower.matches(".*\\b(?:from|join)\\s*\\(\\s*(?:sales_order|customer|order_item|daily_metric)\\b.*")) {
            throw new SqlPolicyException("物理表不允许使用括号包装，请使用明确的表或子查询");
        }
        Set<String> ctes = new LinkedHashSet<>();
        Matcher cteMatcher = CTE.matcher(lower);
        while (cteMatcher.find()) {
            ctes.add(cteMatcher.group(1));
        }
        Set<String> referenced = new LinkedHashSet<>();
        try {
            Statement statement = CCJSqlParserUtil.parse(normalized);
            if (!(statement instanceof Select select)) {
                throw new SqlPolicyException("AST 校验只允许 SELECT 查询");
            }
            PolicyFinder finder = new PolicyFinder();
            Set<String> tables = finder.getTables((Statement) select);
            for (String rawTable : tables) {
                String table = rawTable.toLowerCase(Locale.ROOT).replace("\"", "").replace("`", "");
                referenced.add(table);
            }
            for (String function : finder.functions) {
                if (!FUNCTIONS.contains(function)) {
                    throw new SqlPolicyException("函数不在只读分析白名单中: " + function);
                }
            }
        }
        catch (SqlPolicyException ex) {
            throw ex;
        }
        catch (Exception ex) {
            throw new SqlPolicyException("SQL 解析失败，已按安全策略拒绝执行");
        }
        for (String table : referenced) {
            if (!TABLES.contains(table) && !ctes.contains(table)) {
                throw new SqlPolicyException("表不在当前智能体白名单中: " + table);
            }
        }
        return new Inspection(normalized, List.copyOf(referenced), risks(normalized));
    }

    public String applyPolicy(String sql, CurrentUser user, int requestedLimit) {
        Inspection inspection = inspect(sql);
        String safe = inspection.normalizedSql();
        int limit = Math.max(1, Math.min(requestedLimit, MAX_ROWS));
        String scope = user.regionScope();
        if (scope != null && !scope.isBlank() && !"*".equals(scope)) {
            List<String> regions = new ArrayList<>();
            for (String region : scope.split(",")) {
                String cleaned = region.trim();
                if (!cleaned.isEmpty()) {
                    if (!cleaned.matches("[\\p{IsHan}A-Za-z0-9_-]{1,30}")) {
                        throw new SqlPolicyException("用户区域权限配置无效");
                    }
                    regions.add("'" + cleaned.replace("'", "''") + "'");
                }
            }
            if (regions.isEmpty()) {
                throw new SqlPolicyException("当前用户没有可查询的区域");
            }
            String inList = String.join(",", regions);
            safe = safe.replaceAll("(?i)\\b(from|join)\\s+\"(sales_order|customer|order_item|daily_metric)\"", "$1 $2");
            safe = scopeTable(safe, "sales_order", "region IN (" + inList + ")");
            safe = scopeTable(safe, "customer", "region IN (" + inList + ")");
            safe = scopeTable(safe, "order_item", "order_id IN (SELECT id FROM sales_order WHERE region IN (" + inList + "))");
            safe = scopeTable(safe, "category_sales_daily", "region IN (" + inList + ")");
            String regionDimensions = regions.stream().map(r -> "'region=" + r.substring(1)).toList().toString();
            regionDimensions = regionDimensions.substring(1, regionDimensions.length() - 1);
            safe = scopeTable(safe, "daily_metric", "(dimension NOT LIKE 'region=%' OR dimension IN ("
                    + regionDimensions + "))");
        }
        return "SELECT * FROM (" + safe + ") __max_limited LIMIT " + limit;
    }

    private static final class PolicyFinder extends TablesNamesFinder {
        private final Set<String> functions = new LinkedHashSet<>();

        @Override
        public void visit(Function function) {
            if (function.getName() != null) {
                functions.add(function.getName().toLowerCase(Locale.ROOT));
            }
            super.visit(function);
        }

        @Override
        public void visit(PlainSelect plainSelect) {
            if (plainSelect.getIntoTables() != null && !plainSelect.getIntoTables().isEmpty()) {
                throw new SqlPolicyException("禁止 SELECT INTO 或创建表");
            }
            if (plainSelect.getJoins() != null && plainSelect.getJoins().stream().anyMatch(join -> join.isSimple())) {
                throw new SqlPolicyException("请使用显式 JOIN，禁止逗号隐式连接");
            }
            super.visit(plainSelect);
        }
    }

    private String scopeTable(String sql, String table, String predicate) {
        Pattern pattern = Pattern.compile("(?i)\\b(from|join)\\s+" + table
                + "(?:\\s+(?:as\\s+)?((?!where\\b|join\\b|group\\b|order\\b|limit\\b|on\\b|left\\b|right\\b|inner\\b|full\\b|cross\\b)[a-zA-Z_][a-zA-Z0-9_]*))?");
        Matcher matcher = pattern.matcher(sql);
        StringBuffer rewritten = new StringBuffer();
        while (matcher.find()) {
            String alias = matcher.group(2) == null ? table : matcher.group(2);
            String replacement = matcher.group(1) + " (SELECT * FROM " + table + " WHERE " + predicate + ") " + alias;
            matcher.appendReplacement(rewritten, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(rewritten);
        return rewritten.toString();
    }

    private List<String> risks(String sql) {
        List<String> risks = new ArrayList<>();
        String lower = sql.toLowerCase(Locale.ROOT);
        if (!LIMIT.matcher(lower).find()) {
            risks.add("原 SQL 未限制行数，执行器将强制最多返回 1000 行");
        }
        if (lower.contains("select *")) {
            risks.add("建议明确所需字段，减少网络传输与敏感列暴露");
        }
        if (lower.contains("join") && !lower.contains(" where ")) {
            risks.add("多表查询没有过滤条件，可能扫描较多数据");
        }
        return risks;
    }

    public record Inspection(String normalizedSql, List<String> tables, List<String> risks) {
    }

    public static class SqlPolicyException extends RuntimeException {
        public SqlPolicyException(String message) {
            super(message);
        }
    }
}
