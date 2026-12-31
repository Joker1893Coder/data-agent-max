/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Idempotent scenario definitions only; never pre-seeds successful runs/evaluations. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE - 7)
public class AiScenarioDemoSeedService implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    public AiScenarioDemoSeedService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seed("ROOT_CAUSE", "销售下降根因分析", "ROOT_CAUSE",
                "通过 Agent 多步任务计算当前/基期与维度贡献；贡献不等于因果。",
                "请分析最近一个完整月份销售净额下降的主要贡献维度，并给出可复核证据。", "AgentTaskService");
        seed("TREND", "经营指标趋势", "TREND", "通过真实问数查询观察指标随时间变化。",
                "请按月展示最近12个月销售净额趋势，并说明数据范围。", "ChatService");
        seed("COMPARISON", "期间与分组对比", "COMPARISON", "通过真实问数比较期间或业务分组。",
                "请比较最近两个完整月份各区域销售净额，并列出变化。", "ChatService");
        seed("TOPN", "TopN 排名", "TOPN", "通过真实、有界查询获得指标排名。",
                "请列出最近一个完整月份销售净额最高的前10个区域，并说明排序口径。", "ChatService");
        seed("FORECAST", "RLS 统计预测", "FORECAST",
                "基于已成功任务和 RLS 范围内实际月度营收做1至6个月线性外推。",
                "请基于我提供的已成功 taskId 预测未来3个月销售净额，并列出假设。", "ForecastService");
        seed("COMPLIANCE_RAG", "合规知识检索", "COMPLIANCE_RAG",
                "仅使用当前用户可访问域文档回答问题并保留 chunk 引用。",
                "销售下降复盘应遵守哪些数据权限与证据规则？请给出引用。", "RagService");
        seed("REPORT", "任务证据报告", "REPORT",
                "从已成功 Agent 任务创建真实交付物；缺少任务时只返回所需步骤。",
                "请基于我提供的已成功 taskId 生成 MARKDOWN 分析报告。", "DeliverableService");
    }

    private void seed(String code, String name, String type, String description, String template, String capability) {
        jdbc.update("INSERT INTO ai_scenario(code,name,scenario_type,description,question_template,required_capability,"
                + "enabled) SELECT ?,?,?,?,?,?,TRUE WHERE NOT EXISTS(SELECT 1 FROM ai_scenario WHERE code=?)",
                code, name, type, description, template, capability, code);
    }

}
