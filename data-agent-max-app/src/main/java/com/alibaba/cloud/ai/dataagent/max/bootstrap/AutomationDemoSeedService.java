/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Inert DEMO definitions: disabled, unpublished, and without notification endpoints. */
@Component
@ConditionalOnExpression("${max.data.seed-enabled:true} and ${max.automation.demo-seed-enabled:true}")
@Order(Ordered.LOWEST_PRECEDENCE - 8)
public class AutomationDemoSeedService implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    public AutomationDemoSeedService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Long> owners = jdbc.query("SELECT id FROM app_user WHERE username='admin' AND enabled=TRUE",
                (rs, rowNum) -> rs.getLong(1));
        if (owners.isEmpty()) {
            return;
        }
        long ownerId = owners.get(0);
        seedSkill(ownerId, "DEMO_SALES_OVERVIEW", "DEMO 销售概览", "ANALYSIS", "销售概览", 3600);
        seedSkill(ownerId, "DEMO_CHANNEL_CONTRIBUTION", "DEMO 渠道销售贡献", "ANALYSIS", "各渠道销售额占比", 7200);
        seedSkill(ownerId, "DEMO_PRODUCT_MARGIN", "DEMO 商品毛利分析", "QUERY", "按品类分析商品毛利率", 86400);
        seedChannel(ownerId, "DEMO 钉钉通知（未配置）", "DINGTALK");
        seedChannel(ownerId, "DEMO 邮件 HTTP 网关（未配置）", "EMAIL_GATEWAY");
    }

    private void seedSkill(long ownerId, String code, String name, String type, String question, int interval) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM skill WHERE code=?", Long.class, code);
        if (count != null && count > 0) {
            return;
        }
        Map<String, Object> definition = Map.of("question", question, "demo", true, "execution", "LOCAL_READ_ONLY");
        try {
            jdbc.update("INSERT INTO skill(code,name,skill_type,definition_json,owner_id,domain_code,interval_seconds,"
                    + "enabled,published,next_run_at) VALUES(?,?,?,?,?,'GLOBAL',?,FALSE,FALSE,NULL)",
                    code, name, type, objectMapper.writeValueAsString(definition), ownerId, interval);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("DEMO 技能定义序列化失败", exception);
        }
    }

    private void seedChannel(long ownerId, String name, String type) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM notification_channel WHERE owner_id=? AND name=?",
                Long.class, ownerId, name);
        if (count != null && count > 0) {
            return;
        }
        jdbc.update("INSERT INTO notification_channel(name,channel_type,endpoint_url,secret_secret,owner_id,enabled) "
                + "VALUES(?,?,NULL,NULL,?,TRUE)", name, type, ownerId);
    }

}
