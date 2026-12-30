/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/** A conservative second line of defence; execution must still use a read-only connection. */
@Component
public class SqlGuard {

    public static final int MAX_ROWS = 1000;

    private static final Pattern DANGEROUS = Pattern.compile(
            "(?i)\\b(INSERT|UPDATE|DELETE|MERGE|CREATE|ALTER|DROP|TRUNCATE|GRANT|REVOKE|"
                    + "CALL|EXEC|EXECUTE|COPY|ATTACH|DETACH|VACUUM|ANALYZE|REINDEX|SET|USE|"
                    + "LOCK|UNLOCK|COMMENT|RENAME|REPLACE|UPSERT|IMPORT|LOAD|PREPARE|DEALLOCATE|"
                    + "DO|SHUTDOWN|INSTALL)\\b");

    private static final Pattern LIMIT = Pattern.compile("(?i)\\bLIMIT\\s+(\\d+)");

    /** Validate one SELECT/WITH statement and normalize its row limit. */
    public String validate(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("模型没有返回 SQL");
        }
        String cleaned = SqlExtractor.stripCodeFence(sql).trim();
        while (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        String withoutComments = stripComments(cleaned);
        if (withoutComments.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        if (containsTopLevelSemicolon(withoutComments)) {
            throw new IllegalArgumentException("只允许执行一条只读 SQL");
        }
        String normalized = withoutComments.trim();
        String upper = normalized.toUpperCase(Locale.ROOT);
        if (!(upper.startsWith("SELECT") || upper.startsWith("WITH"))) {
            throw new IllegalArgumentException("只允许 SELECT 或 WITH 查询");
        }
        if (DANGEROUS.matcher(normalized).find()) {
            throw new IllegalArgumentException("SQL 包含非只读或高风险关键字");
        }
        if (upper.matches("(?s).*\\bFOR\\s+(UPDATE|SHARE)\\b.*")
                || upper.matches("(?s).*\\bSELECT\\s+.*\\bINTO\\b.*")) {
            throw new IllegalArgumentException("SQL 包含锁表或写表操作");
        }
        Matcher limit = LIMIT.matcher(normalized);
        if (limit.find()) {
            long requested = Long.parseLong(limit.group(1));
            if (requested > MAX_ROWS) {
                normalized = limit.replaceFirst("LIMIT " + MAX_ROWS);
            }
        }
        else {
            normalized = normalized + " LIMIT " + MAX_ROWS;
        }
        return normalized;
    }

    static String stripComments(String sql) {
        StringBuilder result = new StringBuilder(sql.length());
        boolean singleQuoted = false;
        for (int i = 0; i < sql.length(); i++) {
            char current = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : '\0';
            if (current == '\'' ) {
                result.append(current);
                if (singleQuoted && next == '\'') {
                    result.append(next);
                    i++;
                }
                else {
                    singleQuoted = !singleQuoted;
                }
            }
            else if (!singleQuoted && current == '-' && next == '-') {
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }
                result.append(' ');
            }
            else if (!singleQuoted && current == '/' && next == '*') {
                i += 2;
                while (i + 1 < sql.length()
                        && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i++;
                result.append(' ');
            }
            else {
                result.append(current);
            }
        }
        if (singleQuoted) {
            throw new IllegalArgumentException("SQL 字符串引号不完整");
        }
        return result.toString();
    }

    private static boolean containsTopLevelSemicolon(String sql) {
        boolean quoted = false;
        for (int i = 0; i < sql.length(); i++) {
            char current = sql.charAt(i);
            if (current == '\'') {
                if (quoted && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                    i++;
                }
                else {
                    quoted = !quoted;
                }
            }
            else if (current == ';' && !quoted) {
                return true;
            }
        }
        return false;
    }

}
