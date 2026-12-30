/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.fusion;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.NextValExpression;
import net.sf.jsqlparser.expression.UserVariable;
import net.sf.jsqlparser.expression.VariableAssignment;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Component;

/**
 * Independent external-dataset SQL policy. Unlike the local QueryGuard, table
 * names cannot be a fixed application allow-list, so the AST shape, system
 * schemas and functions are constrained instead.
 */
@Component
public class FusionSqlGuard {

    public static final int MAX_SQL_LENGTH = 20_000;

    private static final Pattern START = Pattern.compile("(?is)^(?:select|with)\\b.*");

    private static final Pattern FORBIDDEN = Pattern.compile("(?i)\\b(?:insert|update|delete|drop|alter|truncate|"
            + "create|merge|grant|revoke|call|copy|attach|detach|execute|commit|rollback|shutdown|prepare|"
            + "show|describe|explain|analyze|refresh|lock|unlock|export|import|install|rename|upsert)\\b");

    private static final Set<String> SYSTEM_SCHEMAS = Set.of("information_schema", "pg_catalog", "pg_toast", "sys",
            "mysql", "performance_schema", "system");

    private static final Set<String> SYSTEM_TABLES = Set.of("pg_authid", "pg_shadow", "pg_stat_activity",
            "pg_settings", "dba_users", "all_users");

    private static final Set<String> FUNCTIONS = Set.of("sum", "avg", "count", "min", "max", "coalesce", "nullif",
            "round", "floor", "ceil", "ceiling", "abs", "mod", "power", "sqrt", "exp", "ln", "log", "log10",
            "dateadd", "datediff", "date_trunc", "formatdatetime", "year", "month", "day", "hour", "minute",
            "second", "current_date", "current_timestamp", "now", "lower", "upper", "substring", "substr",
            "left", "right", "length", "char_length", "character_length", "trim", "ltrim", "rtrim", "replace",
            "concat", "concat_ws", "stddev", "stddev_pop", "stddev_samp", "variance", "var_pop", "var_samp",
            "rank", "dense_rank", "row_number", "lag", "lead", "first_value", "last_value", "ntile",
            "percentile_cont", "percentile_disc", "cast", "convert");

    public String inspect(String sql) {
        if (sql == null || sql.isBlank()) {
            throw bad("融合数据集 SQL 不能为空");
        }
        if (sql.length() > MAX_SQL_LENGTH) {
            throw bad("融合数据集 SQL 超过 20000 字符限制");
        }
        if (sql.indexOf('\0') >= 0 || sql.contains("--") || sql.contains("/*") || sql.contains("*/")
                || sql.indexOf('#') >= 0) {
            throw bad("融合数据集 SQL 不允许包含 NUL 或注释");
        }
        String normalized = sql.trim();
        if (normalized.endsWith(";")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        if (normalized.contains(";")) {
            throw bad("一次只允许执行一条融合只读查询");
        }
        if (!START.matcher(normalized).matches() || FORBIDDEN.matcher(normalized).find()) {
            throw bad("融合数据集只允许单条 SELECT/WITH 只读查询");
        }
        try {
            Statement statement = CCJSqlParserUtil.parse(normalized);
            if (!(statement instanceof Select select) || statement instanceof Values) {
                throw bad("AST 校验只允许 SELECT/WITH 查询");
            }
            if (select.getForClause() != null) {
                throw bad("禁止锁行或事务隔离语句");
            }
            if (select.getWithItemsList() != null) {
                for (WithItem item : select.getWithItemsList()) {
                    if (item.isRecursive()) {
                        throw bad("融合数据集不允许递归 WITH 查询");
                    }
                }
            }
            PolicyFinder finder = new PolicyFinder();
            Set<String> tables = finder.getTables(statement);
            for (String rawTable : tables) {
                String table = rawTable.toLowerCase(Locale.ROOT).replace("\"", "").replace("`", "");
                String[] parts = table.split("\\.");
                for (String part : parts) {
                    if (SYSTEM_SCHEMAS.contains(part) || part.startsWith("pg_temp_")
                            || part.startsWith("pg_toast_temp_")) {
                        throw bad("禁止读取系统元数据");
                    }
                }
                if (SYSTEM_TABLES.contains(parts[parts.length - 1])) {
                    throw bad("禁止读取系统或安全元数据表");
                }
            }
            return normalized;
        }
        catch (ApiException ex) {
            throw ex;
        }
        catch (Exception ex) {
            throw bad("融合 SQL 解析失败，已按安全策略拒绝执行");
        }
    }

    private static ApiException bad(String message) {
        return ApiException.badRequest(message);
    }

    private static void validateFromItem(FromItem item) {
        if (item != null && !(item instanceof Table) && !(item instanceof ParenthesedSelect)) {
            throw bad("FROM/JOIN 只允许普通表或括号 SELECT 子查询");
        }
    }

    private static final class PolicyFinder extends TablesNamesFinder {

        @Override
        public void visit(Function function) {
            String name = function.getName() == null ? "" : function.getName().toLowerCase(Locale.ROOT);
            if (!name.matches("[a-z_][a-z0-9_]*") || !FUNCTIONS.contains(name)) {
                throw bad("函数不在融合只读白名单中: " + name);
            }
            super.visit(function);
        }

        @Override
        public void visit(PlainSelect select) {
            if ((select.getIntoTables() != null && !select.getIntoTables().isEmpty())
                    || select.getIntoTempTable() != null || select.getForMode() != null
                    || select.getForUpdateTable() != null || select.getWait() != null || select.isNoWait()
                    || select.isSkipLocked() || select.getOracleHierarchical() != null
                    || (select.getLateralViews() != null && !select.getLateralViews().isEmpty())
                    || select.getKsqlWindow() != null) {
                throw bad("禁止 SELECT INTO、锁行、流式或非有界查询结构");
            }
            validateFromItem(select.getFromItem());
            if (select.getJoins() != null) {
                for (Join join : select.getJoins()) {
                    if (join.isSimple() || join.isCross() || join.isNatural() || join.isApply() || join.isSemi()
                            || join.isWindowJoin()) {
                        throw bad("禁止隐式、CROSS、NATURAL、APPLY、SEMI 或窗口 JOIN");
                    }
                    validateFromItem(join.getRightItem());
                }
            }
            super.visit(select);
        }

        @Override
        public void visit(ParenthesedSelect select) {
            if (select.getPivot() != null || select.getUnPivot() != null) {
                throw bad("融合数据集不允许 PIVOT/UNPIVOT");
            }
            super.visit(select);
        }

        @Override
        public void visit(WithItem item) {
            if (item.isRecursive()) {
                throw bad("融合数据集不允许递归 WITH 查询");
            }
            super.visit(item);
        }

        @Override
        public void visit(Values values) {
            throw bad("融合数据集不允许 VALUES 语句或 FROM VALUES");
        }

        @Override
        public void visit(TableFunction function) {
            throw bad("融合数据集不允许表函数");
        }

        @Override
        public void visit(LateralSubSelect lateral) {
            throw bad("融合数据集不允许 LATERAL 子查询");
        }

        @Override
        public void visit(TableStatement table) {
            throw bad("融合数据集只允许 SELECT/WITH");
        }

        @Override
        public void visit(ParenthesedFromItem item) {
            throw bad("融合数据集不允许括号 FROM/JOIN 组合");
        }

        @Override
        public void visit(NextValExpression nextVal) {
            throw bad("禁止读取或推进序列");
        }

        @Override
        public void visit(UserVariable variable) {
            throw bad("禁止用户变量");
        }

        @Override
        public void visit(VariableAssignment assignment) {
            throw bad("禁止变量赋值或会话状态修改");
        }
    }
}
