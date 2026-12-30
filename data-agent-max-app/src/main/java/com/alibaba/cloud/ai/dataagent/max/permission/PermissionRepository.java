/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.permission;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.permission.PermissionService.Policy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PermissionRepository {

    private final JdbcTemplate jdbc;

    PermissionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Boolean> findAllowed(String role, String resource, String action) {
        return jdbc.query("SELECT allowed FROM role_policy WHERE role=? AND resource=? AND action=?",
                (rs, rowNumber) -> rs.getBoolean(1), role, resource, action).stream().findFirst();
    }

    List<Policy> findByRole(String role) {
        return jdbc.query("SELECT resource,action,allowed FROM role_policy WHERE role=? ORDER BY resource,action",
                (rs, rowNumber) -> new Policy(rs.getString("resource"), rs.getString("action"),
                        rs.getBoolean("allowed")), role);
    }

    void upsert(String role, String resource, String action, boolean allowed, long actorId) {
        int changed = jdbc.update("UPDATE role_policy SET allowed=?,updated_by=?,updated_at=CURRENT_TIMESTAMP "
                + "WHERE role=? AND resource=? AND action=?", allowed, actorId, role, resource, action);
        if (changed > 0) {
            return;
        }
        try {
            jdbc.update("INSERT INTO role_policy(role,resource,action,allowed,updated_by) VALUES(?,?,?,?,?)", role,
                    resource, action, allowed, actorId);
        }
        catch (DuplicateKeyException exception) {
            // A concurrent upsert won the unique key race; apply the latest value.
            jdbc.update("UPDATE role_policy SET allowed=?,updated_by=?,updated_at=CURRENT_TIMESTAMP "
                    + "WHERE role=? AND resource=? AND action=?", allowed, actorId, role, resource, action);
        }
    }

    void insertMissing(String role, String resource, String action, boolean allowed) {
        jdbc.update("INSERT INTO role_policy(role,resource,action,allowed) SELECT ?,?,?,? WHERE NOT EXISTS "
                + "(SELECT 1 FROM role_policy WHERE role=? AND resource=? AND action=?)", role, resource, action,
                allowed, role, resource, action);
    }

    void deleteRole(String role) {
        jdbc.update("DELETE FROM role_policy WHERE role=?", role);
    }

    void audit(long actorId, String operation, String detail) {
        jdbc.update("INSERT INTO query_audit(trace_id,user_id,question,sql_text,status,row_count,duration_ms,"
                + "model_provider) VALUES(?,?,?,NULL,'SUCCESS',0,0,'PERMISSION')", UUID.randomUUID().toString(),
                actorId, operation + " " + detail);
    }

}
