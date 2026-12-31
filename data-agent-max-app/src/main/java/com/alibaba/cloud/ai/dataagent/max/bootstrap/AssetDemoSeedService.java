/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.assets.AssetService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Eight explicit DEMO issues and reviews, inserted without overwriting human workflow data. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE)
public class AssetDemoSeedService implements ApplicationRunner {

    public static final int DEMO_COUNT = 8;

    private final JdbcTemplate jdbc;

    private final AssetService assets;

    public AssetDemoSeedService(JdbcTemplate jdbc, AssetService assets) {
        this.jdbc = jdbc;
        this.assets = assets;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments arguments) {
        Long admin = userId("admin");
        if (admin == null) {
            return;
        }
        Long analyst = userId("analyst");
        assets.sync();
        List<Long> assetIds = jdbc.queryForList("SELECT id FROM asset_record ORDER BY asset_type,asset_key LIMIT 32",
                Long.class);
        if (assetIds.isEmpty()) {
            return;
        }
        String[] statuses = { "OPEN", "IN_PROGRESS", "RESOLVED", "VERIFIED", "CLOSED", "OPEN", "IN_PROGRESS",
                "RESOLVED" };
        String[] severities = { "CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO", "HIGH", "MEDIUM", "LOW" };
        for (int index = 0; index < DEMO_COUNT; index++) {
            long assetId = assetIds.get(index % assetIds.size());
            String title = "[DEMO] 资产治理问题 " + String.format("%02d", index + 1);
            long issueId = issue(assetId, title, severities[index], statuses[index], index % 2 == 0 ? admin : analyst,
                    admin, index);
            event(issueId, admin, index);
            review(assetId, admin, index);
        }
        // Recompute stored list/overview scores after DEMO workflow evidence is present.
        assets.sync();
    }

    private long issue(long assetId, String title, String severity, String status, Long assignee, long creator,
            int index) {
        List<Long> found = jdbc.queryForList("SELECT id FROM asset_issue WHERE asset_id=? AND title=?", Long.class, assetId,
                title);
        if (!found.isEmpty()) {
            return found.get(0);
        }
        jdbc.update("INSERT INTO asset_issue(asset_id,title,description,severity,status,assignee_id,due_at,created_by) "
                + "VALUES(?,?,?,?,?,?,?,?)", assetId, title,
                "DEMO 本地演示问题，用于验证负责人、严重级别、到期日和状态历史；不代表真实生产事故。" + (index + 1),
                severity, status, assignee == null ? creator : assignee,
                Timestamp.valueOf(LocalDateTime.now().plusDays(index + 1)), creator);
        return jdbc.queryForObject("SELECT id FROM asset_issue WHERE asset_id=? AND title=?", Long.class, assetId, title);
    }

    private void event(long issueId, long actor, int index) {
        jdbc.update("INSERT INTO asset_issue_event(issue_id,event_type,comment,actor_id) SELECT ?,?,?,? WHERE NOT EXISTS "
                + "(SELECT 1 FROM asset_issue_event WHERE issue_id=? AND event_type='DEMO_CREATED')", issueId,
                "DEMO_CREATED", "DEMO 演示问题创建事件 " + (index + 1) + "；事件只追加，不回写历史。", actor, issueId);
    }

    private void review(long assetId, long reviewer, int index) {
        String comment = "[DEMO] 资产复核记录 " + String.format("%02d", index + 1)
                + "：仅用于演示 review 与认证持久化，不是生产认证背书。";
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM asset_review WHERE asset_id=? AND reviewer_id=? "
                + "AND comment=?", Integer.class, assetId, reviewer, comment);
        if (count != null && count > 0) {
            return;
        }
        String status = switch (index % 4) {
            case 0, 1 -> "APPROVED";
            case 2 -> "IN_REVIEW";
            default -> "PENDING";
        };
        jdbc.update("INSERT INTO asset_review(asset_id,reviewer_id,status,comment) VALUES(?,?,?,?)", assetId, reviewer,
                status, comment);
        String certification = switch (status) {
            case "APPROVED" -> "CERTIFIED";
            default -> "IN_REVIEW";
        };
        // Only a newly inserted DEMO review may initialize certification; reruns never overwrite human edits.
        jdbc.update("UPDATE asset_record SET certification=?,updated_at=CURRENT_TIMESTAMP WHERE id=? "
                + "AND certification='UNCERTIFIED'", certification, assetId);
    }

    private Long userId(String username) {
        return jdbc.query("SELECT id FROM app_user WHERE username=?", rs -> rs.next() ? rs.getLong(1) : null, username);
    }
}
