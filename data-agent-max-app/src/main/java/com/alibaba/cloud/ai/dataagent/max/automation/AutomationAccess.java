/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Shared owner identity and domain checks for interactive and scheduled automation. */
@Component
class AutomationAccess {

    private final JdbcTemplate jdbc;

    AutomationAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    CurrentUser enabledUser(long userId) {
        List<CurrentUser> users = jdbc.query("SELECT id,username,display_name,role,region_scope FROM app_user "
                + "WHERE id=? AND enabled=TRUE", (rs, rowNum) -> new CurrentUser(rs.getLong("id"),
                        rs.getString("username"), rs.getString("display_name"), rs.getString("role"),
                        rs.getString("region_scope")), userId);
        if (users.isEmpty()) {
            throw ApiException.forbidden("技能所有者不存在或已停用");
        }
        return users.get(0);
    }

    void requireDomain(String domain, CurrentUser user) {
        if ("GLOBAL".equalsIgnoreCase(domain) || user.isAdmin()) {
            return;
        }
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT id,owner_id,enabled FROM domain_workspace WHERE code=?", domain);
        if (found.isEmpty()) {
            throw ApiException.badRequest("数据域不存在");
        }
        Map<String, Object> workspace = found.get(0);
        Object enabled = value(workspace, "enabled", "ENABLED");
        if (!Boolean.TRUE.equals(enabled)) {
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
            throw ApiException.forbidden("技能所有者不是该数据域成员");
        }
    }

    <T> T asUser(CurrentUser user, Supplier<T> action) {
        AuthenticatedSession previous = AuthContext.findSession().orElse(null);
        AuthContext.set(new AuthenticatedSession(user, "automation-owner", Instant.now().plusSeconds(60)));
        try {
            return action.get();
        }
        finally {
            AuthContext.clear();
            if (previous != null) {
                AuthContext.set(previous);
            }
        }
    }

    static String safeError(Throwable throwable) {
        String value = throwable.getMessage();
        if (value == null || value.isBlank()) {
            value = throwable.getClass().getSimpleName();
        }
        return safeText(value, 900, "自动化执行失败");
    }

    static String safeText(String value, int maxLength, String fallback) {
        String safe = value == null || value.isBlank() ? fallback : value.replaceAll("[\\p{Cntrl}]", " ");
        safe = safe.replaceAll("(?i)(https?://)[^\\s/@]+:[^\\s/@]+@", "$1***@");
        safe = safe.replaceAll("(?i)(access_token|secret|password|api[_-]?key)=([^&\\s]+)", "$1=***");
        return safe.substring(0, Math.min(maxLength, safe.length()));
    }

    private static Object value(Map<String, Object> row, String lower, String upper) {
        return row.containsKey(lower) ? row.get(lower) : row.get(upper);
    }

}
