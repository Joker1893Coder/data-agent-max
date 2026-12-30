/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.agent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.ai.PlanResult;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import org.springframework.stereotype.Component;

/** Deterministic, evidence-bound sales analysis. It never infers causality from correlations. */
@Component
public class SalesDeclineAnalyzer {

    private static final Pattern FULL_DATE = Pattern.compile(
            "(\\d{4})\\s*(?:年|-)\\s*(\\d{1,2})\\s*(?:月|-)\\s*(\\d{1,2})\\s*日?");

    private static final Pattern CN_MONTH = Pattern.compile("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月");

    private static final Pattern ISO_MONTH = Pattern.compile("(\\d{4})-(\\d{1,2})(?!-\\d)");

    private static final Pattern YEAR = Pattern.compile("(\\d{4})\\s*年");

    private final QueryExecutionService queries;

    public SalesDeclineAnalyzer(QueryExecutionService queries) {
        this.queries = queries;
    }

    public PreparedPlan prepare(String question, PlanResult planner) {
        return new PreparedPlan(planner, periodFor(question), List.of("识别指标、期间与非因果分析边界",
                "汇总当前期、上一基期和去年同期", "计算环比与同比并保留不可比空值",
                "按 region、channel、category 下钻", "验证空结果、截断与汇总一致性", "生成贡献排名、建议与证据引用"));
    }

    public AnalysisResult analyze(AgentTaskService.TaskRecord task, CurrentUser user, PreparedPlan plan, StepSink sink) {
        List<String> warnings = new ArrayList<>();
        Map<String, Object> summaryInput = new LinkedHashMap<>();
        summaryInput.put("period", plan.period());
        summaryInput.put("metrics", List.of("revenue", "orders"));

        StepData summary = executeQuery(task, user, plan, "SEMANTIC_QUERY", "汇总当前期、基期与去年同期",
                summaryQuery(plan.period(), false), 10, summaryInput, sink);
        BigDecimal current = requiredNumber(summary, "current_revenue");
        BigDecimal baseline = requiredNumber(summary, "baseline_revenue");
        BigDecimal previousYear = requiredNumber(summary, "previous_year_revenue");
        BigDecimal currentOrders = requiredNumber(summary, "current_orders");
        BigDecimal baselineOrders = requiredNumber(summary, "baseline_orders");
        BigDecimal previousYearOrders = requiredNumber(summary, "previous_year_orders");
        if (currentOrders.signum() == 0 || baselineOrders.signum() == 0 || current.signum() <= 0
                || baseline.signum() <= 0) {
            throw new AnalysisException("EMPTY_CURRENT_OR_BASELINE", "当前期或基期没有有效销售数据，已停止分析，未生成结论");
        }
        if (previousYearOrders.signum() == 0) {
            warnings.add("去年同期没有销售数据，同比增长率标记为不可比，不按零基期计算");
        }

        Double mom = growth(current, baseline);
        Double yoy = previousYearOrders.signum() == 0 || previousYear.signum() == 0 ? null
                : growth(current, previousYear);
        Map<String, Object> comparisonOutput = new LinkedHashMap<>();
        comparisonOutput.put("currentRevenue", current);
        comparisonOutput.put("baselineRevenue", baseline);
        comparisonOutput.put("previousYearRevenue", previousYear);
        comparisonOutput.put("currentOrders", currentOrders);
        comparisonOutput.put("baselineOrders", baselineOrders);
        comparisonOutput.put("momGrowthRate", mom);
        comparisonOutput.put("yoyGrowthRate", yoy);
        comparisonOutput.put("formula", "(current-baseline)/baseline；零基期或缺失基期返回 null");
        comparisonOutput.put("evidence", List.of(evidence(summary.step(), "current/baseline/revenue/orders",
                "当前期、上一基期与去年同期来自同一 RLS 查询")));
        AgentTaskService.AgentStep comparisonStep = sink.record(new AgentTaskService.StepDraft("COMPARISON",
                "计算环比与同比", "COMPLETED", summaryInput, comparisonOutput, null, null, null, 0));

        List<DimensionData> dimensions = new ArrayList<>();
        dimensions.add(drilldown(task, user, plan, "region", "地区", summaryInput, sink));
        dimensions.add(drilldown(task, user, plan, "channel", "渠道", summaryInput, sink));
        dimensions.add(drilldown(task, user, plan, "category", "品类", summaryInput, sink));

        List<Map<String, Object>> checks = new ArrayList<>();
        for (DimensionData dimension : dimensions) {
            if (dimension.result().rows().isEmpty()) {
                throw new AnalysisException("EMPTY_DRILLDOWN",
                        dimension.label() + "下钻为空，与汇总数据不一致，已停止生成贡献排名");
            }
            verifyTotal(checks, dimension.dimension(), "current", current, sum(dimension, "current_revenue"));
            verifyTotal(checks, dimension.dimension(), "baseline", baseline, sum(dimension, "baseline_revenue"));
        }

        Map<String, Object> validationOutput = new LinkedHashMap<>();
        validationOutput.put("valid", true);
        validationOutput.put("checks", checks);
        validationOutput.put("warnings", warnings);
        validationOutput.put("emptyResultPolicy", "当前/基期或必需下钻为空即失败");
        validationOutput.put("truncationPolicy", "任何证据查询截断即失败，避免不完整贡献排名");
        AgentTaskService.AgentStep validationStep = sink.record(new AgentTaskService.StepDraft("VALIDATION",
                "验证空结果、截断和汇总一致性", "COMPLETED", summaryInput, validationOutput, null, null, null, 0));

        List<Map<String, Object>> rankings = new ArrayList<>();
        for (DimensionData dimension : dimensions) {
            rankings.addAll(rank(dimension, current, baseline));
        }
        rankings.sort(Comparator.comparing(item -> (BigDecimal) item.get("declineAmount"),
                Comparator.nullsLast(Comparator.reverseOrder())));

        List<Map<String, Object>> evidence = new ArrayList<>();
        evidence.add(evidence(summary.step(), "current_revenue,baseline_revenue,previous_year_revenue",
                "当前、基期和去年同期净销售额汇总"));
        evidence.add(evidence(comparisonStep, "mom_growth_rate,yoy_growth_rate",
                "同环比由上述汇总计算，不重新解释缺失基期"));
        for (DimensionData dimension : dimensions) {
            evidence.add(evidence(dimension.step(), dimension.dimension() + ".revenue_delta",
                    dimension.label() + "当前与基期差值用于贡献排名，不构成因果证明"));
        }
        evidence.add(evidence(validationStep, "validation", "空结果、截断和维度汇总一致性检查"));

        String conclusion = conclusion(current, baseline, mom, yoy, rankings, summary.step(), comparisonStep,
                validationStep);
        List<String> recommendations = recommendations(rankings);
        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("analysisMode", "DETERMINISTIC_LOCAL_ANALYSIS");
        delivery.put("plannerMode", plan.planner().mode());
        delivery.put("conclusion", conclusion);
        delivery.put("contributionRankings", rankings);
        delivery.put("recommendations", recommendations);
        delivery.put("evidence", evidence);
        delivery.put("warnings", warnings);
        delivery.put("causalityBoundary", "维度变化与整体下降的相关结构和贡献度，不是因果证明");
        sink.record(new AgentTaskService.StepDraft("DELIVERY", "结论、贡献排名与核验建议", "COMPLETED",
                Map.of("validationStepId", validationStep.id()), delivery, null, null, null, 0));
        return new AnalysisResult(conclusion);
    }

    private DimensionData drilldown(AgentTaskService.TaskRecord task, CurrentUser user, PreparedPlan plan,
            String dimension, String label, Map<String, Object> input, StepSink sink) {
        QuerySpec query = dimensionSpec(plan.period(), dimension, false);
        StepData data = executeQuery(task, user, plan, "DRILLDOWN", "按" + label + "下钻当前与基期", query, 1000,
                input, sink);
        return new DimensionData(dimension, label, data.step(), data.result());
    }

    private StepData executeQuery(AgentTaskService.TaskRecord task, CurrentUser user, PreparedPlan plan, String type,
            String title, QuerySpec original, int limit, Map<String, Object> input, StepSink sink) {
        long started = System.nanoTime();
        try {
            QueryExecutionService.QueryResult result = queries.execute(original.sql(), user,
                    task.question() + " / " + title, plan.planner().provider(), limit);
            validateResultShape(result, title);
            StepData data = completeQueryStep(task, type, title, original.sql(), result, input, started, sink, false, null);
            return data;
        }
        catch (RuntimeException exception) {
            String error = safeError(exception);
            Map<String, Object> failedOutput = new LinkedHashMap<>();
            failedOutput.put("status", "FAILED");
            failedOutput.put("error", error);
            failedOutput.put("safeAlternativeAvailable", true);
            AgentTaskService.AgentStep failed = sink.record(new AgentTaskService.StepDraft(type, title, "FAILED", input,
                    failedOutput, original.sql(), null, error, elapsed(started)));
            if (original.fallbackSql() == null || original.fallbackSql().isBlank()
                    || original.fallbackSql().equals(original.sql())) {
                throw new AnalysisException("SQL_EXECUTION_FAILED", title + "失败且没有安全替代查询：" + error);
            }
            long correctionStarted = System.nanoTime();
            Map<String, Object> correctionInput = new LinkedHashMap<>(input);
            correctionInput.put("correctedFromStepId", failed.id());
            correctionInput.put("boundedRetry", 1);
            correctionInput.put("safeAlternative", true);
            try {
                QueryExecutionService.QueryResult corrected = queries.execute(original.fallbackSql(), user,
                        task.question() + " / " + title + " / CORRECTION", plan.planner().provider(), limit);
                validateResultShape(corrected, title + "安全替代");
                StepData data = completeQueryStep(task, "CORRECTION", title + "（一次有界安全替代）",
                        original.fallbackSql(), corrected, correctionInput, correctionStarted, sink, true, failed.id());
                return data;
            }
            catch (RuntimeException second) {
                String secondError = safeError(second);
                sink.record(new AgentTaskService.StepDraft("CORRECTION", title + "（一次有界安全替代）", "FAILED",
                        correctionInput, Map.of("status", "FAILED", "error", secondError, "retryLimit", 1),
                        original.fallbackSql(), null, secondError, elapsed(correctionStarted)));
                throw new AnalysisException("CORRECTION_FAILED", title + "及一次安全替代均失败：" + secondError);
            }
        }
    }

    private StepData completeQueryStep(AgentTaskService.TaskRecord task, String type, String title, String sql,
            QueryExecutionService.QueryResult result, Map<String, Object> input, long started, StepSink sink,
            boolean corrected, Long correctedFromStepId) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("stepId", null);
        output.put("traceId", result.traceId());
        output.put("columns", result.columns());
        output.put("rows", result.rows());
        output.put("rowCount", result.rowCount());
        output.put("totalRows", result.totalRows());
        output.put("truncated", result.totalRows() > result.rowCount());
        output.put("cached", result.cached());
        output.put("corrected", corrected);
        if (correctedFromStepId != null) {
            output.put("correctedFromStepId", correctedFromStepId);
        }
        AgentTaskService.AgentStep step = sink.record(new AgentTaskService.StepDraft(type, title, "COMPLETED", input,
                output, sql, result.traceId(), null, elapsed(started)));
        output.put("stepId", step.id());
        sink.updateOutput(step, output);
        return new StepData(step, result);
    }

    private void validateResultShape(QueryExecutionService.QueryResult result, String title) {
        if (result.rows() == null || result.columns() == null) {
            throw new AnalysisException("INVALID_QUERY_RESULT", title + "返回结构不完整，已停止分析");
        }
        if (result.totalRows() > result.rowCount() || result.rowCount() > result.rows().size()) {
            throw new AnalysisException("RESULT_TRUNCATED", title + "结果被安全上限截断，已停止生成不完整结论");
        }
        if (result.rows().isEmpty()) {
            throw new AnalysisException("EMPTY_QUERY_RESULT", title + "返回空结果，已停止分析");
        }
    }

    private QuerySpec summaryQuery(Period period, boolean fallback) {
        String select = "SELECT "
                + conditionalSum("net_amount", period.currentStart(), period.currentEnd(), "current_revenue") + ","
                + conditionalSum("net_amount", period.baselineStart(), period.baselineEnd(), "baseline_revenue") + ","
                + conditionalSum("net_amount", period.yoyStart(), period.yoyEnd(), "previous_year_revenue") + ","
                + conditionalCount(period.currentStart(), period.currentEnd(), "current_orders") + ","
                + conditionalCount(period.baselineStart(), period.baselineEnd(), "baseline_orders") + ","
                + conditionalCount(period.yoyStart(), period.yoyEnd(), "previous_year_orders") + " ";
        String range = " WHERE order_date >= " + period.yoyStart() + " AND order_date < " + period.currentEnd();
        String primary = "WITH sales_period AS (SELECT order_date,net_amount FROM sales_order" + range + ") "
                + select + "FROM sales_period LIMIT 1";
        String alternative = select + "FROM sales_order" + range + " LIMIT 1";
        return new QuerySpec(fallback ? alternative : primary, fallback ? null : alternative);
    }

    private QuerySpec dimensionSpec(Period period, String dimension, boolean fallback) {
        if (!List.of("region", "channel", "category").contains(dimension)) {
            throw new AnalysisException("INVALID_DIMENSION", "不允许的下钻维度");
        }
        boolean category = "category".equals(dimension);
        if (category) {
            String select = "SELECT category AS dimension_value,"
                    + conditionalSum("revenue", "metric_date", period.currentStart(), period.currentEnd(),
                            "current_revenue")
                    + "," + conditionalSum("revenue", "metric_date", period.baselineStart(), period.baselineEnd(),
                            "baseline_revenue")
                    + "," + conditionalSum("orders", "metric_date", period.currentStart(), period.currentEnd(),
                            "current_orders")
                    + "," + conditionalSum("orders", "metric_date", period.baselineStart(), period.baselineEnd(),
                            "baseline_orders")
                    + " FROM category_sales_daily WHERE metric_date >= " + period.baselineStart()
                    + " AND metric_date < " + period.currentEnd()
                    + " GROUP BY category ORDER BY current_revenue DESC,category LIMIT 1000";
            String alternative = select.replace("ORDER BY current_revenue DESC,category",
                    "ORDER BY dimension_value,category");
            return new QuerySpec(fallback ? alternative : select, fallback ? null : alternative);
        }
        String date = category ? "op.order_date" : "order_date";
        String amount = category ? "oi.net_amount" : "net_amount";
        String select = "SELECT " + (category ? "p.category" : dimension) + " AS dimension_value,"
                + conditionalSum(amount, date, period.currentStart(), period.currentEnd(), "current_revenue") + ","
                + conditionalSum(amount, date, period.baselineStart(), period.baselineEnd(), "baseline_revenue") + ","
                + conditionalCount(date, period.currentStart(), period.currentEnd(), "current_orders") + ","
                + conditionalCount(date, period.baselineStart(), period.baselineEnd(), "baseline_orders") + " ";
        String from = category
                ? "FROM order_period op JOIN order_item oi ON oi.order_id=op.id JOIN product p ON p.id=oi.product_id"
                : "FROM sales_order";
        String where = category ? "" : " WHERE " + date + " >= " + period.baselineStart() + " AND " + date + " < "
                + period.currentEnd();
        String group = " GROUP BY " + (category ? "p.category" : dimension) + " ORDER BY current_revenue DESC,"
                + (category ? "p.category" : dimension) + " LIMIT 1000";
        String orderPeriod = category ? "WITH order_period AS (SELECT id,order_date FROM sales_order WHERE order_date >= "
                + period.baselineStart() + " AND order_date < " + period.currentEnd() + ") " : "";
        String primary = orderPeriod + select + from + where + group;
        String alternative = orderPeriod + select + from + where
                + group.replace("ORDER BY current_revenue DESC", "ORDER BY dimension_value");
        return new QuerySpec(fallback ? alternative : primary, fallback ? null : alternative);
    }

    private static String conditionalSum(String amount, String start, String end, String alias) {
        return conditionalSum(amount, "order_date", start, end, alias);
    }

    private static String conditionalSum(String amount, String date, String start, String end, String alias) {
        return "COALESCE(SUM(CASE WHEN " + date + " >= " + start + " AND " + date + " < " + end + " THEN " + amount
                + " ELSE 0 END),0) AS " + alias;
    }

    private static String conditionalCount(String start, String end, String alias) {
        return conditionalCount("order_date", start, end, alias);
    }

    private static String conditionalCount(String date, String start, String end, String alias) {
        return "COUNT(CASE WHEN " + date + " >= " + start + " AND " + date + " < " + end + " THEN 1 END) AS " + alias;
    }

    private static BigDecimal requiredNumber(StepData data, String column) {
        if (data.result().rows().size() != 1) {
            throw new AnalysisException("INVALID_SUMMARY_ROWS", "销售汇总必须恰好返回一行");
        }
        int index = columnIndex(data.result().columns(), column);
        Object value = data.result().rows().get(0).get(index);
        BigDecimal number = decimal(value);
        if (number == null) {
            throw new AnalysisException("MISSING_METRIC", "汇总指标 " + column + " 缺失，未按零值猜测");
        }
        return number;
    }

    private static int columnIndex(List<String> columns, String name) {
        for (int i = 0; i < columns.size(); i++) {
            if (name.equalsIgnoreCase(columns.get(i))) {
                return i;
            }
        }
        throw new AnalysisException("MISSING_COLUMN", "查询结果缺少必需列 " + name);
    }

    private static BigDecimal sum(DimensionData data, String column) {
        int index = columnIndex(data.result().columns(), column);
        BigDecimal total = BigDecimal.ZERO;
        for (List<Object> row : data.result().rows()) {
            BigDecimal value = decimal(row.get(index));
            if (value == null) {
                throw new AnalysisException("MISSING_DRILLDOWN_METRIC", data.label() + "下钻存在空指标，无法验证汇总");
            }
            total = total.add(value);
        }
        return total;
    }

    private static void verifyTotal(List<Map<String, Object>> checks, String dimension, String period,
            BigDecimal expected, BigDecimal actual) {
        BigDecimal tolerance = expected.abs().max(actual.abs()).multiply(BigDecimal.valueOf(0.00000001))
                .max(BigDecimal.valueOf(0.01));
        boolean passed = expected.subtract(actual).abs().compareTo(tolerance) <= 0;
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("name", dimension + "_" + period + "_revenue_reconciliation");
        check.put("expected", expected);
        check.put("actual", actual);
        check.put("tolerance", tolerance);
        check.put("passed", passed);
        checks.add(check);
        if (!passed) {
            throw new AnalysisException("INCONSISTENT_TOTALS", dimension + " 的 " + period
                    + " 维度汇总与总汇总不一致，expected=" + expected + ",actual=" + actual);
        }
    }

    private static List<Map<String, Object>> rank(DimensionData data, BigDecimal current, BigDecimal baseline) {
        int valueIndex = columnIndex(data.result().columns(), "dimension_value");
        int currentIndex = columnIndex(data.result().columns(), "current_revenue");
        int baselineIndex = columnIndex(data.result().columns(), "baseline_revenue");
        BigDecimal overallDecline = baseline.subtract(current);
        List<Map<String, Object>> values = new ArrayList<>();
        BigDecimal dimensionDeclines = BigDecimal.ZERO;
        for (List<Object> row : data.result().rows()) {
            BigDecimal currentValue = requiredRowNumber(row, currentIndex, data.label());
            BigDecimal baselineValue = requiredRowNumber(row, baselineIndex, data.label());
            BigDecimal delta = currentValue.subtract(baselineValue);
            BigDecimal decline = delta.negate();
            if (decline.signum() > 0) {
                dimensionDeclines = dimensionDeclines.add(decline);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimension", data.dimension());
            item.put("dimensionValue", String.valueOf(row.get(valueIndex)));
            item.put("currentRevenue", currentValue);
            item.put("baselineRevenue", baselineValue);
            item.put("delta", delta);
            item.put("declineAmount", decline.signum() > 0 ? decline : null);
            values.add(item);
        }
        BigDecimal denominator = overallDecline.signum() > 0 ? overallDecline : dimensionDeclines;
        for (Map<String, Object> item : values) {
            BigDecimal decline = (BigDecimal) item.get("declineAmount");
            item.put("contributionShare", decline == null || denominator.signum() == 0 ? null
                    : decline.divide(denominator, 8, RoundingMode.HALF_UP));
            item.put("interpretation", "相关结构变化与下降贡献，不是因果效应");
        }
        values.removeIf(item -> item.get("declineAmount") == null);
        values.sort(Comparator.comparing(item -> (BigDecimal) item.get("declineAmount"), Comparator.reverseOrder()));
        return values;
    }

    private static BigDecimal requiredRowNumber(List<Object> row, int index, String label) {
        BigDecimal value = decimal(row.get(index));
        if (value == null) {
            throw new AnalysisException("MISSING_DRILLDOWN_METRIC", label + "下钻存在空指标");
        }
        return value;
    }

    private static String conclusion(BigDecimal current, BigDecimal baseline, Double mom, Double yoy,
            List<Map<String, Object>> rankings, AgentTaskService.AgentStep summary,
            AgentTaskService.AgentStep comparison, AgentTaskService.AgentStep validation) {
        StringBuilder text = new StringBuilder("[DETERMINISTIC_LOCAL_ANALYSIS] 当前期净销售额 ")
                .append(current.setScale(2, RoundingMode.HALF_UP)).append("，基期 ")
                .append(baseline.setScale(2, RoundingMode.HALF_UP)).append("，环比 ")
                .append(formatRate(mom)).append("，同比 ").append(formatRate(yoy)).append("。证据[step=")
                .append(summary.id()).append(",trace=").append(summary.traceId()).append(";step=")
                .append(comparison.id()).append(",trace=").append(comparison.traceId()).append("]。");
        if (current.compareTo(baseline) < 0) {
            text.append("当前期较基期下降 ").append(baseline.subtract(current).setScale(2, RoundingMode.HALF_UP));
        }
        else {
            text.append("当前期较基期未下降，不套用销售下降叙事");
        }
        if (!rankings.isEmpty()) {
            Map<String, Object> top = rankings.get(0);
            text.append("。最大负向贡献项为 ").append(top.get("dimension")).append("=")
                    .append(top.get("dimensionValue")).append("，下降贡献额 ").append(top.get("declineAmount"));
        }
        else {
            text.append("。三个维度均未发现负向贡献项");
        }
        return text.append("。排名描述相关结构和算术贡献，不证明因果；建议结合订单、价格、折扣和业务事件进一步核验。验证证据[step=")
                .append(validation.id()).append(",trace=").append(validation.traceId()).append("]。按建议复核后再形成结论。")
                .toString();
    }

    private static List<String> recommendations(List<Map<String, Object>> rankings) {
        if (rankings.isEmpty()) {
            return List.of("复核指标口径和期间完整性；当前没有可排序的负向贡献项，不应编造下降原因。");
        }
        List<String> suggestions = new ArrayList<>();
        rankings.stream().limit(3).forEach(item -> suggestions.add("优先核验 " + item.get("dimension") + "="
                + item.get("dimensionValue") + " 的订单量、成交价、折扣及同期业务事件；贡献排名仅用于排查优先级，需用业务记录或对照实验验证因果。"));
        suggestions.add("复核证据中的 SQL、traceId、RLS 区域范围和汇总一致性检查后，再由业务负责人确认结论。");
        return List.copyOf(suggestions);
    }

    private static Map<String, Object> evidence(AgentTaskService.AgentStep step, String metric, String explanation) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("stepId", step.id());
        evidence.put("traceId", step.traceId());
        evidence.put("metric", metric);
        evidence.put("explanation", explanation);
        evidence.put("sql", step.sql());
        return evidence;
    }

    private static Double growth(BigDecimal current, BigDecimal baseline) {
        if (baseline.signum() == 0) {
            return null;
        }
        return current.subtract(baseline).divide(baseline, 10, RoundingMode.HALF_UP).doubleValue();
    }

    private static String formatRate(Double value) {
        return value == null ? "不可比" : String.format(Locale.ROOT, "%.2f%%", value * 100);
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        try {
            return new BigDecimal(String.valueOf(value));
        }
        catch (NumberFormatException exception) {
            return null;
        }
    }

    private static Period periodFor(String question) {
        String text = question == null ? "" : question;
        try {
            Matcher fullDate = FULL_DATE.matcher(text);
            if (fullDate.find()) {
                LocalDate start = LocalDate.of(Integer.parseInt(fullDate.group(1)), Integer.parseInt(fullDate.group(2)),
                        Integer.parseInt(fullDate.group(3)));
                return fixedPeriod(start, start.plusDays(1), start.minusDays(1), start, start.minusYears(1),
                        start.plusDays(1).minusYears(1), start + " 当日");
            }
            Matcher cnMonth = CN_MONTH.matcher(text);
            Matcher isoMonth = ISO_MONTH.matcher(text);
            boolean cnFound = cnMonth.find();
            boolean isoFound = !cnFound && isoMonth.find();
            if (cnFound || isoFound) {
                Matcher selected = cnFound ? cnMonth : isoMonth;
                YearMonth month = YearMonth.of(Integer.parseInt(selected.group(1)), Integer.parseInt(selected.group(2)));
                LocalDate start = month.atDay(1);
                LocalDate end = month.plusMonths(1).atDay(1);
                return fixedPeriod(start, end, month.minusMonths(1).atDay(1), start,
                        month.minusYears(1).atDay(1), end.minusYears(1), month + " 自然月");
            }
            Matcher year = YEAR.matcher(text);
            if (year.find()) {
                int value = Integer.parseInt(year.group(1));
                LocalDate start = LocalDate.of(value, 1, 1);
                LocalDate end = start.plusYears(1);
                return fixedPeriod(start, end, start.minusYears(1), start, start.minusYears(1), start,
                        value + " 自然年");
            }
        }
        catch (DateTimeException | NumberFormatException exception) {
            throw new AnalysisException("INVALID_PERIOD", "问题中的日期无效，请提供有效年、月或日期");
        }
        String currentStart = "DATE_TRUNC('MONTH', (SELECT MAX(order_date) FROM sales_order))";
        String currentEnd = "DATEADD('MONTH', 1, " + currentStart + ")";
        return new Period(currentStart, currentEnd,
                "DATEADD('MONTH', -1, " + currentStart + ")", currentStart,
                "DATEADD('YEAR', -1, " + currentStart + ")", "DATEADD('YEAR', -1, " + currentEnd + ")",
                "RLS 范围内数据最新自然月", "上一自然月", "去年同一自然月");
    }

    private static Period fixedPeriod(LocalDate currentStart, LocalDate currentEnd, LocalDate baselineStart,
            LocalDate baselineEnd, LocalDate yoyStart, LocalDate yoyEnd, String label) {
        return new Period(date(currentStart), date(currentEnd), date(baselineStart), date(baselineEnd), date(yoyStart),
                date(yoyEnd), label, "上一等长期间", "去年同期");
    }

    private static String date(LocalDate value) {
        return "DATE '" + value + "'";
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static String safeError(Throwable throwable) {
        String message = throwable.getMessage() == null ? throwable.getClass().getSimpleName() : throwable.getMessage();
        String safe = message.replaceAll("[\\p{Cntrl}]", " ");
        return safe.substring(0, Math.min(900, safe.length()));
    }

    public interface StepSink {

        AgentTaskService.AgentStep record(AgentTaskService.StepDraft draft);

        void updateOutput(AgentTaskService.AgentStep step, Object output);

    }

    public record Period(String currentStart, String currentEnd, String baselineStart, String baselineEnd,
            String yoyStart, String yoyEnd, String currentLabel, String baselineLabel, String yoyLabel) {
    }

    public record PreparedPlan(PlanResult planner, Period period, List<String> steps) {

        public PreparedPlan {
            steps = List.copyOf(steps == null ? List.of() : steps);
        }

    }

    public record AnalysisResult(String summary) {
    }

    private record QuerySpec(String sql, String fallbackSql) {
    }

    private record StepData(AgentTaskService.AgentStep step, QueryExecutionService.QueryResult result) {
    }

    private record DimensionData(String dimension, String label, AgentTaskService.AgentStep step,
            QueryExecutionService.QueryResult result) {
    }

    public static class AnalysisException extends RuntimeException {

        private final String code;

        public AnalysisException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }

    }

}
