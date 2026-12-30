/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Builds a bounded, least-privilege prompt with lexically relevant semantic context. */
@Component
public class PromptBuilder {

    static final int MAX_SYSTEM_PROMPT_CHARS = 24_000;
    private static final int MAX_METRICS = 8;
    private static final int MAX_EXAMPLES = 6;
    private static final int MAX_QUESTION_CHARS = 4_000;

    static final String WHITELIST_SCHEMA = """
            customer(id, customer_code, name, segment, region, city, lifetime_value, created_at)
            product(id, sku, name, category, brand, unit_price, cost, active)
            sales_order(id, order_no, customer_id, order_date, region, channel, status,
              payment_method, currency, gross_amount, discount_amount, net_amount, quantity, salesperson)
            order_item(id, order_id, product_id, quantity, unit_price, discount, net_amount)
            marketing_campaign(id, name, channel, start_date, end_date, budget, spend,
              impressions, clicks, conversions)
            daily_metric(id, metric_date, metric_code, dimension, metric_value, target_value)
            Relationships: sales_order.customer_id=customer.id (many orders to one customer);
              order_item.order_id=sales_order.id (many items to one order);
              order_item.product_id=product.id (many items to one product).
            """;

    private final JdbcTemplate jdbcTemplate;

    public PromptBuilder(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public String buildSystemPrompt() {
        return buildSystemPrompt(null);
    }

    public String buildSystemPrompt(String question) {
        StringBuilder prompt = new StringBuilder(8192);
        prompt.append("你是企业数据分析 SQL 规划器。只能使用下方白名单表和字段，")
                .append("生成兼容 H2 PostgreSQL mode 的单条只读 SELECT/WITH 查询。\n")
                .append("禁止 INSERT/UPDATE/DELETE/DDL、多语句、注释、SELECT INTO 和锁表。")
                .append("必须带 LIMIT，且最大为 1000；聚合查询也要带 LIMIT。\n")
                .append("只返回一个 JSON 对象，不要 Markdown、代码围栏或解释：")
                .append("{\"sql\":\"SELECT ... LIMIT 1000\",\"answer\":\"简短中文查询说明\"}。\n")
                .append("answer 只能说明将分析什么，不得编造查询结果或声称已经执行 SQL。\n")
                .append("问题不清楚时不得随意选择指标，返回 ")
                .append("{\"sql\":\"SELECT 'clarification_required' AS status WHERE 1 = 0 LIMIT 1\",")
                .append("\"answer\":\"需要用户补充的具体信息\"}；超域或写操作同理，但 status 使用 ")
                .append("out_of_domain，answer 说明拒绝原因。空结果 SQL 不得读取业务表。\n\n")
                .append("白名单 schema：\n").append(WHITELIST_SCHEMA)
                .append("\n指标与日期口径：\n")
                .append("- 营收=订单或订单项 net_amount 合计；订单量=订单数；客单价=订单净金额平均值。")
                .append("毛利率=(订单项净金额-销量*商品成本)合计/订单项净金额合计；")
                .append("折扣率=discount_amount 合计/gross_amount 合计。\n")
                .append("- 复购率先按 customer_id 预聚合订单数，再计算订单数>=2 的客户/购买客户；")
                .append("目标完成率=metric_value 合计/target_value 合计；营销效率包含 ROI/CTR/CPC/CPA/转化率。\n")
                .append("- 显式日期使用左闭右开区间；月度使用自然月，月别名是双引号 \"month\"，")
                .append("FORMATDATETIME(order_date, 'yyyy-MM') 仅用于展示。\n")
                .append("- 同比连接去年同月，环比连接上一日历月；基期数据要在过滤前扩展，")
                .append("缺失或基期为零时变化率返回 NULL，不得将缺失误作零。\n")
                .append("- JOIN 必须保持事实粒度：订单项 JOIN 后只累加 oi.net_amount，")
                .append("不得累加 sales_order.net_amount；订单数使用 COUNT(DISTINCT oi.order_id)。\n")
                .append("\n语义同义词（用于理解，不得据此创造白名单外字段）：\n")
                .append(SemanticLexicon.promptText());
        appendMetrics(prompt, question);
        appendExamples(prompt, question);
        return prompt.length() <= MAX_SYSTEM_PROMPT_CHARS ? prompt.toString()
                : prompt.substring(0, MAX_SYSTEM_PROMPT_CHARS);
    }

    public String buildUserPrompt(String question) {
        return "用户问题：\n" + boundedQuestion(question) + "\n\n只输出符合约束的 SQL JSON。";
    }

    public String buildCorrectionPrompt(String question, String previousContent, String validationError) {
        String previous = previousContent == null ? "" : previousContent;
        if (previous.length() > 8000) {
            previous = previous.substring(0, 8000);
        }
        String error = validationError == null ? "" : validationError;
        if (error.length() > 1000) {
            error = error.substring(0, 1000);
        }
        return "用户问题：\n" + boundedQuestion(question)
                + "\n\n上一次输出未通过校验：" + error
                + "\n上一次输出：\n" + previous
                + "\n\n请修正后只返回 {\"sql\":\"...\",\"answer\":\"...\"}，不要输出其他内容。";
    }

    private void appendMetrics(StringBuilder prompt, String question) {
        List<Metric> metrics = jdbcTemplate.query("SELECT code, name, expression, dimensions, description "
                + "FROM semantic_metric WHERE enabled = TRUE ORDER BY code LIMIT 50",
                (resultSet, rowNum) -> new Metric(resultSet.getString(1), resultSet.getString(2),
                        resultSet.getString(3), resultSet.getString(4), resultSet.getString(5)));
        metrics.sort(Comparator.comparingInt((Metric metric) -> relevance(question, metric.searchText())).reversed()
                .thenComparing(Metric::code));
        prompt.append("\n按词法相关选择的已启用 semantic_metric（代码 | 名称 | 表达式 | 维度 | 描述）：\n");
        int added = 0;
        for (Metric metric : metrics) {
            if (added >= MAX_METRICS || question != null && !question.isBlank()
                    && relevance(question, metric.searchText()) == 0) {
                continue;
            }
            String line = "- " + nullToEmpty(metric.code()) + " | " + nullToEmpty(metric.name()) + " | "
                    + nullToEmpty(metric.expression()) + " | " + nullToEmpty(metric.dimensions()) + " | "
                    + nullToEmpty(metric.description()) + "\n";
            if (!appendWithinBudget(prompt, line)) {
                return;
            }
            added++;
        }
        if (added == 0) {
            appendWithinBudget(prompt, "- 无高相关指标；不得自行发明指标定义。\n");
        }
    }

    private void appendExamples(StringBuilder prompt, String question) {
        List<Example> examples = new ArrayList<>(jdbcTemplate.query(
                "SELECT id, question, sql_text, usage_count FROM query_example "
                        + "WHERE verified = TRUE ORDER BY usage_count DESC, id LIMIT 100",
                (resultSet, rowNum) -> new Example(resultSet.getLong(1), resultSet.getString(2),
                        resultSet.getString(3), resultSet.getInt(4))));
        examples.sort(Comparator.comparingInt((Example example) -> relevance(question, example.searchText())).reversed()
                .thenComparing(Comparator.comparingInt(Example::usageCount).reversed())
                .thenComparingLong(Example::id));
        prompt.append("\n按词法相关选择的已验证 query_example（仅作语义参考，不复制过滤条件）：\n");
        int added = 0;
        for (Example example : examples) {
            if (added >= MAX_EXAMPLES || question != null && !question.isBlank()
                    && relevance(question, example.searchText()) == 0) {
                continue;
            }
            String line = "- 问题：" + nullToEmpty(example.question()) + "\n  SQL："
                    + nullToEmpty(example.sql()) + "\n";
            if (!appendWithinBudget(prompt, line)) {
                return;
            }
            added++;
        }
        if (added == 0) {
            appendWithinBudget(prompt, "- 无高相关示例；请依据 schema 和指标定义，不要套用无关示例。\n");
        }
    }

    private static boolean appendWithinBudget(StringBuilder prompt, String text) {
        int remaining = MAX_SYSTEM_PROMPT_CHARS - prompt.length();
        if (remaining <= 0) {
            return false;
        }
        prompt.append(text, 0, Math.min(remaining, text.length()));
        return text.length() <= remaining;
    }

    private static int relevance(String question, String candidate) {
        return question == null || question.isBlank() ? 0 : SemanticLexicon.relevance(question, candidate);
    }

    private static String boundedQuestion(String question) {
        String value = question == null ? "" : question.trim();
        return value.length() <= MAX_QUESTION_CHARS ? value : value.substring(0, MAX_QUESTION_CHARS);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record Metric(String code, String name, String expression, String dimensions, String description) {
        String searchText() {
            return nullToEmpty(code) + " " + nullToEmpty(name) + " " + nullToEmpty(expression) + " "
                    + nullToEmpty(dimensions) + " " + nullToEmpty(description);
        }
    }

    private record Example(long id, String question, String sql, int usageCount) {
        String searchText() {
            return nullToEmpty(question) + " " + nullToEmpty(sql);
        }
    }

}
