/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/** Deterministic, credential-free Chinese analytics planner with explicit semantic boundaries. */
@Component
public class LocalPlanner implements AiPlanner {

    public static final String PROVIDER = "local";
    public static final String MODEL = "deterministic-local";

    private static final Pattern FULL_DATE = Pattern.compile(
            "(\\d{4})\\s*(?:年|-)\\s*(\\d{1,2})\\s*(?:月|-)\\s*(\\d{1,2})\\s*日?");
    private static final Pattern YEAR_MONTH = Pattern.compile("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月");
    private static final Pattern YEAR = Pattern.compile("(\\d{4})\\s*年");
    private static final Pattern RECENT_MONTHS = Pattern.compile(
            "最近\\s*(\\d{1,3}|十二|二十四|三|六)\\s*个?月");
    private static final Pattern TOP = Pattern.compile("(?i)(?:TOP\\s*(\\d+)|前\\s*(\\d+)\\s*(?:个|名|款|种)?)");

    @Override
    public PlanResult plan(String question, Long modelId) {
        String text = question == null ? "" : question.trim();
        Optional<PlanResult> safety = safetyPlan(text);
        if (safety.isPresent()) {
            return safety.get();
        }

        if (SemanticLexicon.containsAny(text, "营销效率", "活动效率", "营销效果", "活动效果", "营销回报",
                "投入产出", "roi", "ctr", "cpc", "cpa", "点击率", "转化率", "获客成本")) {
            return campaignEfficiency(text);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.TARGET)
                && SemanticLexicon.containsAny(text, "目标完成", "目标达成", "达成率", "完成率", "目标进度")) {
            String predicate = datePredicate(text, "metric_date");
            return result("SELECT metric_code, SUM(metric_value) AS actual_value, SUM(target_value) AS target_value, "
                    + "CASE WHEN SUM(target_value) = 0 THEN 0 ELSE SUM(metric_value) / SUM(target_value) END "
                    + "AS completion_rate FROM daily_metric" + predicate
                    + " GROUP BY metric_code ORDER BY metric_code LIMIT 1000",
                    "按指标汇总所选日期范围内的实际值与目标值，目标完成率 = 实际值合计 / 目标值合计。", 0.96);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.REPEAT_PURCHASE)) {
            return repeatPurchase(text);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.DISCOUNT)) {
            return discountRate(text);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.GROSS_MARGIN)) {
            return grossMargin(text);
        }
        if (isTopRequest(text) && SemanticLexicon.containsAny(text, "商品", "产品", "SKU", "单品")) {
            return topProducts(text);
        }
        if (isTopRequest(text) && SemanticLexicon.containsAny(text, "客户", "顾客", "会员")) {
            return topCustomers(text);
        }
        if (SemanticLexicon.containsAny(text, "客户分层", "客户分群", "客群", "客户等级", "客户分布",
                "顾客分层", "会员分层")) {
            return result("SELECT segment, COUNT(*) AS customers, SUM(lifetime_value) AS lifetime_value, "
                    + "AVG(lifetime_value) AS average_lifetime_value FROM customer"
                    + datePredicate(text, "created_at")
                    + " GROUP BY segment ORDER BY lifetime_value DESC, segment LIMIT 1000",
                    "按客户分层统计客户数、生命周期价值总额和均值。", 0.95);
        }
        boolean mom = SemanticLexicon.containsAny(text, "环比", "上月相比", "mom");
        boolean yoy = SemanticLexicon.containsAny(text, "同比", "去年同期", "year over year", "yoy");
        if (mom || yoy) {
            if (!SemanticLexicon.has(text, SemanticLexicon.REVENUE)
                    && !SemanticLexicon.has(text, SemanticLexicon.ORDERS)) {
                return clarification("同比/环比请明确为营收或订单量，例如“2025年营收同比”；其他指标暂不自动推断。");
            }
            return monthlyComparison(text, mom, yoy);
        }
        if (isMonthlyTrend(text)) {
            return monthlyTrend(text);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.REGION)
                && (SemanticLexicon.containsAny(text, "销售")
                        || SemanticLexicon.has(text, SemanticLexicon.REVENUE)
                        || SemanticLexicon.has(text, SemanticLexicon.ORDERS) || isTopRequest(text))) {
            return dimensionSales(text, "region", "地区");
        }
        if (SemanticLexicon.has(text, SemanticLexicon.CHANNEL)
                && (SemanticLexicon.containsAny(text, "销售")
                        || SemanticLexicon.has(text, SemanticLexicon.REVENUE)
                        || SemanticLexicon.has(text, SemanticLexicon.ORDERS) || isTopRequest(text)
                        || SemanticLexicon.containsAny(text, "占比", "贡献"))) {
            return dimensionSales(text, "channel", "渠道");
        }
        if (SemanticLexicon.has(text, SemanticLexicon.CATEGORY)) {
            return categorySales(text);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.AOV)) {
            return averageOrderValue(text);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.ORDERS)
                && !SemanticLexicon.has(text, SemanticLexicon.REVENUE)) {
            return result("SELECT COUNT(*) AS orders FROM sales_order" + datePredicate(text, "order_date")
                    + " LIMIT 1000", "统计所选日期范围内的销售订单数量。", 0.97);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.REVENUE)
                && !SemanticLexicon.has(text, SemanticLexicon.ORDERS)) {
            return result("SELECT SUM(net_amount) AS revenue FROM sales_order"
                    + datePredicate(text, "order_date") + " LIMIT 1000",
                    "汇总所选日期范围内销售订单的净金额，日期采用左闭右开区间。", 0.97);
        }
        if (SemanticLexicon.has(text, SemanticLexicon.REVENUE)
                && SemanticLexicon.has(text, SemanticLexicon.ORDERS)) {
            return result("SELECT COUNT(*) AS orders, SUM(net_amount) AS revenue, "
                    + "AVG(net_amount) AS average_order_value FROM sales_order"
                    + datePredicate(text, "order_date") + " LIMIT 1000",
                    "在同一订单粒度汇总订单量、净销售额和客单价。", 0.96);
        }
        if (isGenericSalesExploration(text)) {
            return result("SELECT COUNT(*) AS orders, COALESCE(SUM(net_amount), 0) AS revenue, "
                    + "COALESCE(AVG(net_amount), 0) AS average_order_value FROM sales_order"
                    + datePredicate(text, "order_date") + " LIMIT 1000",
                    "生成通用销售汇总探索，包含订单量、净销售额和客单价。", 0.85);
        }
        if (isTopRequest(text)) {
            return clarification("请明确 TopN 的排名对象（商品、客户、地区、渠道或品类）及指标，例如“2025年销售额TOP 5商品”。");
        }
        return clarification("暂时无法确定分析指标或维度。请补充营收、订单量、客单价、毛利率、折扣率、复购率、目标完成或营销效率等信息；也可以直接说“销售概览”。");
    }

    /** Safety preflight shared with the remote planner; no business table is read for a refusal. */
    Optional<PlanResult> safetyPlan(String question) {
        String text = question == null ? "" : question.trim();
        if (text.isEmpty()) {
            return Optional.of(clarification("问题为空。请输入销售分析问题，或明确指定指标、维度和日期范围。"));
        }
        if (SemanticLexicon.containsAny(text, "删除数据", "修改订单", "写入数据", "删表", "drop table",
                "delete from", "insert into", "绕过权限", "读取密码", "导出密码", "系统元数据")) {
            return Optional.of(refusal("该请求涉及写操作、凭据或越权访问，已拒绝；未生成任何业务数据查询。"));
        }
        if (SemanticLexicon.containsAny(text, "天气", "股价", "股票推荐", "彩票", "病历", "诊断病情",
                "身份证号", "银行卡密码", "写小说", "政治立场", "翻译这篇")) {
            return Optional.of(refusal("该问题超出销售、订单、客户、商品、营销和目标指标分析范围，未编造答案或生成业务查询。"));
        }
        try {
            dateBounds(text);
        }
        catch (DateTimeException | NumberFormatException exception) {
            return Optional.of(clarification("问题中的日期无效。请使用有效日期，例如“2025年7月”或“2025-07-15”。"));
        }
        return Optional.empty();
    }

    private static PlanResult campaignEfficiency(String text) {
        String predicate = campaignDatePredicate(text);
        return result("SELECT id, name, channel, spend, impressions, clicks, conversions, "
                + "CASE WHEN spend = 0 THEN 0 ELSE 1.0 * conversions / spend END AS roi, "
                + "CASE WHEN impressions = 0 THEN 0 ELSE 1.0 * clicks / impressions END AS ctr, "
                + "CASE WHEN clicks = 0 THEN 0 ELSE 1.0 * spend / clicks END AS cpc, "
                + "CASE WHEN conversions = 0 THEN 0 ELSE 1.0 * spend / conversions END AS cpa, "
                + "CASE WHEN clicks = 0 THEN 0 ELSE 1.0 * conversions / clicks END AS conversion_rate "
                + "FROM marketing_campaign" + predicate + " ORDER BY roi DESC, id LIMIT 1000",
                "按活动汇总投入与转化，并计算 ROI、CTR、CPC、CPA 和转化率；日期条件按活动有效期与分析区间是否相交判断。", 0.94);
    }

    private static PlanResult repeatPurchase(String text) {
        boolean byRegion = SemanticLexicon.has(text, SemanticLexicon.REGION);
        String dimension = byRegion ? "region, " : "";
        String groupDimension = byRegion ? "region, " : "";
        String sql = "WITH customer_orders AS (SELECT " + dimension
                + "customer_id, COUNT(*) AS orders FROM sales_order" + datePredicate(text, "order_date")
                + " GROUP BY " + groupDimension + "customer_id) SELECT " + dimension
                + "COUNT(*) AS purchasing_customers, SUM(CASE WHEN orders >= 2 THEN 1 ELSE 0 END) AS repeat_customers, "
                + "CASE WHEN COUNT(*) = 0 THEN 0 ELSE 1.0 * SUM(CASE WHEN orders >= 2 THEN 1 ELSE 0 END) / COUNT(*) END "
                + "AS repeat_purchase_rate FROM customer_orders"
                + (byRegion ? " GROUP BY region ORDER BY repeat_purchase_rate DESC, region" : "")
                + " LIMIT 1000";
        return result(sql, "先在客户粒度预聚合订单数，再计算复购客户占比（期间订单数不少于 2），避免 JOIN 放大。", 0.96);
    }

    private static PlanResult discountRate(String text) {
        String dimension = null;
        String group = null;
        if (isMonthlyTrend(text)) {
            dimension = "FORMATDATETIME(order_date, 'yyyy-MM') AS \"month\"";
            group = "FORMATDATETIME(order_date, 'yyyy-MM')";
        }
        else if (SemanticLexicon.has(text, SemanticLexicon.REGION)) {
            dimension = "region";
            group = "region";
        }
        else if (SemanticLexicon.has(text, SemanticLexicon.CHANNEL)) {
            dimension = "channel";
            group = "channel";
        }
        String sql = "SELECT " + (dimension == null ? "" : dimension + ", ")
                + "SUM(gross_amount) AS gross_amount, SUM(discount_amount) AS discount_amount, "
                + "CASE WHEN SUM(gross_amount) = 0 THEN 0 ELSE SUM(discount_amount) / SUM(gross_amount) END "
                + "AS discount_rate FROM sales_order" + datePredicate(text, "order_date")
                + (group == null ? "" : " GROUP BY " + group + " ORDER BY discount_rate DESC, " + group)
                + " LIMIT 1000";
        return result(sql, "折扣率 = 订单折扣金额合计 / 原价金额合计；未用单订单折扣率的简单平均代替整体折扣率。", 0.96);
    }

    private static PlanResult grossMargin(String text) {
        String dimension = null;
        if (SemanticLexicon.has(text, SemanticLexicon.CATEGORY)) {
            dimension = "p.category";
        }
        else if (SemanticLexicon.has(text, SemanticLexicon.REGION)) {
            dimension = "so.region";
        }
        else if (SemanticLexicon.has(text, SemanticLexicon.CHANNEL)) {
            dimension = "so.channel";
        }
        String grossProfit = "SUM(oi.net_amount - oi.quantity * p.cost)";
        String sql = "SELECT " + (dimension == null ? "" : dimension + ", ")
                + "SUM(oi.net_amount) AS revenue, " + grossProfit + " AS gross_profit, "
                + "CASE WHEN SUM(oi.net_amount) = 0 THEN 0 ELSE " + grossProfit
                + " / SUM(oi.net_amount) END AS gross_margin_rate "
                + "FROM order_item oi JOIN sales_order so ON so.id = oi.order_id "
                + "JOIN product p ON p.id = oi.product_id" + datePredicate(text, "so.order_date")
                + (dimension == null ? "" : " GROUP BY " + dimension + " ORDER BY gross_margin_rate DESC, " + dimension)
                + " LIMIT 1000";
        return result(sql, "以订单项为事实粒度计算毛利（净金额 − 销量 × 商品成本）及毛利率，避免订单金额被明细 JOIN 重复累计。", 0.95);
    }

    private static PlanResult topProducts(String text) {
        int top = extractTop(text);
        return result("SELECT p.sku, p.name, p.category, SUM(oi.quantity) AS units, "
                + "SUM(oi.net_amount) AS revenue, COUNT(DISTINCT oi.order_id) AS orders "
                + "FROM order_item oi JOIN sales_order so ON so.id = oi.order_id "
                + "JOIN product p ON p.id = oi.product_id" + datePredicate(text, "so.order_date")
                + " GROUP BY p.id, p.sku, p.name, p.category ORDER BY revenue DESC, p.sku LIMIT " + top,
                "按订单项净销售额生成商品 TOP " + top + "，订单数按 order_id 去重，销量与销售额不会因 JOIN 放大。", 0.97);
    }

    private static PlanResult topCustomers(String text) {
        int top = extractTop(text);
        return result("SELECT c.id, c.customer_code, c.name, c.segment, SUM(so.net_amount) AS revenue, "
                + "COUNT(*) AS orders FROM sales_order so JOIN customer c ON c.id = so.customer_id"
                + datePredicate(text, "so.order_date")
                + " GROUP BY c.id, c.customer_code, c.name, c.segment ORDER BY revenue DESC, c.id LIMIT " + top,
                "按客户汇总订单净金额并生成 TOP " + top + "；客户与订单为多对一关系，不引入订单明细重复。", 0.96);
    }

    private static PlanResult monthlyTrend(String text) {
        return result("SELECT FORMATDATETIME(order_date, 'yyyy-MM') AS \"month\", SUM(net_amount) AS revenue, "
                + "COUNT(*) AS orders FROM sales_order" + datePredicate(text, "order_date")
                + " GROUP BY FORMATDATETIME(order_date, 'yyyy-MM') ORDER BY \"month\" LIMIT 1000",
                "按自然月汇总净销售额和订单量并升序展示；月份由订单日期计算，不按字符串截取过滤。", 0.97);
    }

    private static PlanResult monthlyComparison(String text, boolean mom, boolean yoy) {
        String metric = SemanticLexicon.has(text, SemanticLexicon.ORDERS)
                && !SemanticLexicon.has(text, SemanticLexicon.REVENUE) ? "orders" : "revenue";
        StringBuilder select = new StringBuilder("SELECT FORMATDATETIME(current_month.month_start, 'yyyy-MM') "
                + "AS \"month\", current_month.revenue, current_month.orders");
        StringBuilder joins = new StringBuilder();
        if (mom) {
            select.append(", CASE WHEN previous_month.").append(metric).append(" IS NULL OR previous_month.")
                    .append(metric).append(" = 0 THEN NULL ELSE 1.0 * (current_month.").append(metric)
                    .append(" - previous_month.").append(metric).append(") / previous_month.").append(metric)
                    .append(" END AS mom_growth_rate");
            joins.append(" LEFT JOIN monthly previous_month ON previous_month.month_start = ")
                    .append("DATEADD('MONTH', -1, current_month.month_start)");
        }
        if (yoy) {
            select.append(", CASE WHEN previous_year.").append(metric).append(" IS NULL OR previous_year.")
                    .append(metric).append(" = 0 THEN NULL ELSE 1.0 * (current_month.").append(metric)
                    .append(" - previous_year.").append(metric).append(") / previous_year.").append(metric)
                    .append(" END AS yoy_growth_rate");
            joins.append(" LEFT JOIN monthly previous_year ON previous_year.month_start = ")
                    .append("DATEADD('YEAR', -1, current_month.month_start)");
        }
        DateBounds bounds = dateBounds(text);
        String baselineStart = bounds == null ? null
                : yoy ? "DATEADD('YEAR', -1, " + bounds.start() + ")"
                        : "DATEADD('MONTH', -1, " + bounds.start() + ")";
        String ctePredicate = bounds == null ? ""
                : " WHERE order_date >= " + baselineStart + " AND order_date < " + bounds.end();
        String currentPredicate = bounds == null ? ""
                : " WHERE current_month.month_start >= " + bounds.start()
                        + " AND current_month.month_start < " + bounds.end();
        String sql = "WITH monthly AS (SELECT DATE_TRUNC('MONTH', order_date) AS month_start, "
                + "SUM(net_amount) AS revenue, COUNT(*) AS orders FROM sales_order"
                + ctePredicate + " GROUP BY DATE_TRUNC('MONTH', order_date)) "
                + select + " FROM monthly current_month" + joins + currentPredicate
                + " ORDER BY current_month.month_start LIMIT 1000";
        return result(sql, "按自然月先聚合，再与上一日历月/去年同月连接计算"
                + ("orders".equals(metric) ? "订单量" : "营收")
                + "变化率；基期向分析区间前扩展，缺少可比基期时返回 NULL，不把缺失误作零。", 0.96);
    }

    private static PlanResult dimensionSales(String text, String column, String label) {
        boolean share = SemanticLexicon.containsAny(text, "占比", "贡献率", "贡献占比");
        int limit = isTopRequest(text) ? extractTop(text) : SqlGuard.MAX_ROWS;
        String sql = "SELECT " + column + ", SUM(net_amount) AS revenue, COUNT(*) AS orders"
                + (share ? ", COALESCE(1.0 * SUM(net_amount) / "
                        + "NULLIF(SUM(SUM(net_amount)) OVER (), 0), 0) AS revenue_share" : "")
                + " FROM sales_order" + datePredicate(text, "order_date") + " GROUP BY " + column
                + " ORDER BY revenue DESC, " + column + " LIMIT " + limit;
        return result(sql, "按" + label + "汇总净销售额和订单量" + (share ? "，并以窗口总额计算销售占比。" : "。"), 0.97);
    }

    private static PlanResult categorySales(String text) {
        int limit = isTopRequest(text) ? extractTop(text) : SqlGuard.MAX_ROWS;
        return result("SELECT p.category, SUM(oi.net_amount) AS revenue, SUM(oi.quantity) AS units, "
                + "COUNT(DISTINCT oi.order_id) AS orders FROM order_item oi "
                + "JOIN sales_order so ON so.id = oi.order_id JOIN product p ON p.id = oi.product_id"
                + datePredicate(text, "so.order_date")
                + " GROUP BY p.category ORDER BY revenue DESC, p.category LIMIT " + limit,
                "按商品品类汇总订单项净销售额和销量，订单数去重；不在明细 JOIN 后累加订单头金额。", 0.96);
    }

    private static PlanResult averageOrderValue(String text) {
        String dimension = SemanticLexicon.has(text, SemanticLexicon.REGION) ? "region"
                : SemanticLexicon.has(text, SemanticLexicon.CHANNEL) ? "channel" : null;
        String sql = "SELECT " + (dimension == null ? "" : dimension + ", ")
                + "AVG(net_amount) AS average_order_value, COUNT(*) AS orders FROM sales_order"
                + datePredicate(text, "order_date")
                + (dimension == null ? "" : " GROUP BY " + dimension
                        + " ORDER BY average_order_value DESC, " + dimension)
                + " LIMIT 1000";
        return result(sql, "客单价按订单净金额的平均值计算" + (dimension == null ? "。" : "，并按" + dimension + "分组。"), 0.97);
    }

    private static boolean isMonthlyTrend(String text) {
        return SemanticLexicon.containsAny(text, "月度趋势", "每月趋势", "按月", "月度销售", "每月销售",
                "月度营收", "月度订单", "月趋势", "monthly trend")
                || SemanticLexicon.containsAny(text, "趋势") && SemanticLexicon.has(text, SemanticLexicon.MONTH)
                || SemanticLexicon.containsAny(text, "趋势") && (SemanticLexicon.has(text, SemanticLexicon.REVENUE)
                        || SemanticLexicon.has(text, SemanticLexicon.ORDERS));
    }

    private static boolean isGenericSalesExploration(String text) {
        return SemanticLexicon.containsAny(text, "随便看看", "销售概览", "销售探索", "销售汇总", "经营概览",
                "总体销售", "整体销售", "看看销售", "分析一下销售", "分析销售");
    }

    private static boolean isTopRequest(String text) {
        return TOP.matcher(text).find() || SemanticLexicon.containsAny(text, "TOP商品", "TOP 商品", "TOP产品",
                "排行", "热销", "排名", "最畅销");
    }

    private static int extractTop(String text) {
        Matcher matcher = TOP.matcher(text);
        if (!matcher.find()) {
            return 10;
        }
        String value = matcher.group(1) == null ? matcher.group(2) : matcher.group(1);
        try {
            return Math.max(1, Math.min(SqlGuard.MAX_ROWS, Integer.parseInt(value)));
        }
        catch (NumberFormatException exception) {
            return 10;
        }
    }

    private static String datePredicate(String text, String column) {
        DateBounds bounds = dateBounds(text);
        return bounds == null ? "" : " WHERE " + column + " >= " + bounds.start()
                + " AND " + column + " < " + bounds.end();
    }

    private static String campaignDatePredicate(String text) {
        DateBounds bounds = dateBounds(text);
        return bounds == null ? "" : " WHERE start_date < " + bounds.end() + " AND end_date >= " + bounds.start();
    }

    private static DateBounds dateBounds(String text) {
        Matcher fullDate = FULL_DATE.matcher(text);
        if (fullDate.find()) {
            LocalDate start = LocalDate.of(Integer.parseInt(fullDate.group(1)), Integer.parseInt(fullDate.group(2)),
                    Integer.parseInt(fullDate.group(3)));
            return literalDates(start, start.plusDays(1));
        }
        Matcher yearMonth = YEAR_MONTH.matcher(text);
        if (yearMonth.find()) {
            YearMonth start = YearMonth.of(Integer.parseInt(yearMonth.group(1)), Integer.parseInt(yearMonth.group(2)));
            return literalDates(start.atDay(1), start.plusMonths(1).atDay(1));
        }
        Matcher year = YEAR.matcher(text);
        if (year.find()) {
            int value = Integer.parseInt(year.group(1));
            if (value < 1 || value > 9998) {
                throw new DateTimeException("year out of range");
            }
            return literalDates(LocalDate.of(value, 1, 1), LocalDate.of(value + 1, 1, 1));
        }
        Matcher recent = RECENT_MONTHS.matcher(text);
        if (recent.find()) {
            int months = parseMonths(recent.group(1));
            if (months < 1 || months > 120) {
                throw new DateTimeException("month range out of bounds");
            }
            return new DateBounds("DATEADD('MONTH', " + (1 - months) + ", DATE_TRUNC('MONTH', CURRENT_DATE))",
                    "DATEADD('MONTH', 1, DATE_TRUNC('MONTH', CURRENT_DATE))");
        }
        if (SemanticLexicon.containsAny(text, "本月", "这个月")) {
            return new DateBounds("DATE_TRUNC('MONTH', CURRENT_DATE)",
                    "DATEADD('MONTH', 1, DATE_TRUNC('MONTH', CURRENT_DATE))");
        }
        if (SemanticLexicon.containsAny(text, "上月")) {
            return new DateBounds("DATEADD('MONTH', -1, DATE_TRUNC('MONTH', CURRENT_DATE))",
                    "DATE_TRUNC('MONTH', CURRENT_DATE)");
        }
        if (SemanticLexicon.containsAny(text, "今年", "本年")) {
            return new DateBounds("DATE_TRUNC('YEAR', CURRENT_DATE)",
                    "DATEADD('YEAR', 1, DATE_TRUNC('YEAR', CURRENT_DATE))");
        }
        if (SemanticLexicon.containsAny(text, "去年")) {
            return new DateBounds("DATEADD('YEAR', -1, DATE_TRUNC('YEAR', CURRENT_DATE))",
                    "DATE_TRUNC('YEAR', CURRENT_DATE)");
        }
        return null;
    }

    private static int parseMonths(String value) {
        return switch (value) {
            case "三" -> 3;
            case "六" -> 6;
            case "十二" -> 12;
            case "二十四" -> 24;
            default -> Integer.parseInt(value);
        };
    }

    private static DateBounds literalDates(LocalDate start, LocalDate end) {
        return new DateBounds("DATE '" + start + "'", "DATE '" + end + "'");
    }

    private static PlanResult clarification(String message) {
        return safeEmpty("clarification_required", message);
    }

    private static PlanResult refusal(String message) {
        return safeEmpty("out_of_domain", message);
    }

    private static PlanResult safeEmpty(String status, String message) {
        return new PlanResult("SELECT '" + status + "' AS status WHERE 1 = 0 LIMIT 1", message, 0.05,
                PROVIDER, MODEL, "local", List.of(
                        new PlanStep("intent", "COMPLETED", 0, "安全边界检查"),
                        new PlanStep("clarification", "COMPLETED", 0, "返回空结果说明，不查询或编造业务数据")));
    }

    private static PlanResult result(String sql, String answer, double confidence) {
        List<PlanStep> steps = List.of(
                new PlanStep("intent", "COMPLETED", 0, "本地语义别名、指标、维度与日期识别"),
                new PlanStep("sql", "COMPLETED", 0, "生成只读 SQL，控制 JOIN 粒度与行数上限"));
        return new PlanResult(sql, answer, confidence, PROVIDER, MODEL, "local", steps);
    }

    private record DateBounds(String start, String end) {
    }

}
