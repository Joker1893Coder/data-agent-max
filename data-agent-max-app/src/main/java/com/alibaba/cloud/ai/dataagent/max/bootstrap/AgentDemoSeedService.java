/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Two explicitly synthetic, completed DEMO tasks. Existing rows are never reset. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE - 8)
public class AgentDemoSeedService implements ApplicationRunner {

    public static final String FIRST_TASK_ID = "demo-agent-sales-decline-001";

    public static final String SECOND_TASK_ID = "demo-agent-sales-decline-002";

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    public AgentDemoSeedService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Long owner = jdbc.query("SELECT id FROM app_user WHERE username='admin'", (rs, rowNum) -> rs.getLong(1))
                .stream().findFirst().orElseGet(() -> jdbc.queryForObject("SELECT MIN(id) FROM app_user", Long.class));
        if (owner == null) {
            return;
        }
        seed(owner, new SeedTask(FIRST_TASK_ID, "DEMO：2025年7月销售为什么下降？", "2025-07", "2025-06",
                bd("98000"), bd("125000"), bd("110000"), 910, 1100, 970,
                List.of(dimension("region", "华东", "40000", "55000", "华南", "58000", "70000"),
                        dimension("channel", "线上", "60000", "80000", "门店", "38000", "45000"),
                        dimension("category", "家电", "50000", "68000", "数码", "48000", "57000"))));
        seed(owner, new SeedTask(SECOND_TASK_ID, "DEMO：2025年8月销售下降复盘", "2025-08", "2025-07",
                bd("132000"), bd("150000"), bd("125000"), 1180, 1320, 1110,
                List.of(dimension("region", "华东", "72000", "85000", "华南", "60000", "65000"),
                        dimension("channel", "线上", "84000", "100000", "门店", "48000", "50000"),
                        dimension("category", "家电", "70000", "85000", "数码", "62000", "65000"))));
    }

    private void seed(long owner, SeedTask task) {
        Long existing = jdbc.queryForObject("SELECT COUNT(*) FROM agent_task WHERE id=?", Long.class, task.id());
        if (existing != null && existing > 0) {
            return;
        }
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("analysisMode", "DEMO_DETERMINISTIC_SYNTHETIC");
        plan.put("syntheticData", true);
        plan.put("steps", List.of("INTENT", "PLAN", "SEMANTIC_QUERY", "COMPARISON", "DRILLDOWN", "VALIDATION",
                "DELIVERY"));
        jdbc.update("INSERT INTO agent_task(id,user_id,domain_code,question,status,plan_json,confidence,requires_review,"
                + "completed_at) VALUES(?,?,'GLOBAL',?,'SUCCEEDED',?,0.99,FALSE,CURRENT_TIMESTAMP)", task.id(), owner,
                task.question(), json(plan));

        Map<String, Long> stepIds = new LinkedHashMap<>();
        Map<String, String> traceIds = new LinkedHashMap<>();
        int taskNumber = FIRST_TASK_ID.equals(task.id()) ? 1 : 2;
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("question", task.question());
        input.put("domainCode", "GLOBAL");
        input.put("currentPeriod", task.currentPeriod());
        input.put("baselinePeriod", task.baselinePeriod());
        input.put("demo", true);
        input.put("syntheticData", true);

        addStep(task.id(), taskNumber, 1, "INTENT", "识别 DEMO 销售下降分析意图", input,
                Map.of("metric", "net_amount", "demo", true, "causalInference", false), null, stepIds, traceIds);
        addStep(task.id(), taskNumber, 2, "PLAN", "生成 DEMO 多步分析计划", input, plan,
                "SELECT SUM(net_amount) AS revenue FROM sales_order LIMIT 1", stepIds, traceIds);

        String summarySql = summarySql(task);
        Map<String, Object> summaryOutput = queryOutput(trace(taskNumber, 3),
                List.of("current_revenue", "baseline_revenue", "previous_year_revenue", "current_orders",
                        "baseline_orders", "previous_year_orders"),
                List.of(List.of(task.current(), task.baseline(), task.previousYear(), task.currentOrders(),
                        task.baselineOrders(), task.previousYearOrders())));
        stepIds.put("summary", addStep(task.id(), taskNumber, 3, "SEMANTIC_QUERY", "DEMO 当前与基期汇总", input,
                summaryOutput, summarySql, stepIds, traceIds));

        BigDecimal mom = growth(task.current(), task.baseline());
        BigDecimal yoy = growth(task.current(), task.previousYear());
        Map<String, Object> comparison = new LinkedHashMap<>();
        comparison.put("currentRevenue", task.current());
        comparison.put("baselineRevenue", task.baseline());
        comparison.put("previousYearRevenue", task.previousYear());
        comparison.put("momGrowthRate", mom);
        comparison.put("yoyGrowthRate", yoy);
        comparison.put("formula", "(current-baseline)/baseline");
        comparison.put("evidence", List.of(evidence(stepIds.get("summary"), traceIds.get("step3"), summarySql,
                "DEMO 合成汇总证据，不代表真实查询")));
        stepIds.put("comparison", addStep(task.id(), taskNumber, 4, "COMPARISON", "DEMO 同环比计算", input,
                comparison, null, stepIds, traceIds));

        List<Map<String, Object>> rankings = new ArrayList<>();
        for (int i = 0; i < task.dimensions().size(); i++) {
            DimensionSeed dimension = task.dimensions().get(i);
            int sequence = 5 + i;
            String sql = dimensionSql(task, dimension.name());
            List<String> columns = List.of("dimension_value", "current_revenue", "baseline_revenue", "current_orders",
                    "baseline_orders");
            List<List<Object>> rows = new ArrayList<>();
            for (int row = 0; row < dimension.values().size(); row++) {
                DimensionValue value = dimension.values().get(row);
                rows.add(List.of(value.value(), value.current(), value.baseline(), 100 - row * 10, 120 - row * 10));
            }
            Map<String, Object> output = queryOutput(trace(taskNumber, sequence), columns, rows);
            long stepId = addStep(task.id(), taskNumber, sequence, "DRILLDOWN",
                    "DEMO " + dimension.name() + " 下钻", input, output, sql, stepIds, traceIds);
            stepIds.put(dimension.name(), stepId);
            rankings.addAll(rankings(dimension));
        }
        rankings.sort((left, right) -> ((BigDecimal) right.get("declineAmount"))
                .compareTo((BigDecimal) left.get("declineAmount")));

        List<Map<String, Object>> checks = new ArrayList<>();
        for (DimensionSeed dimension : task.dimensions()) {
            checks.add(Map.of("name", dimension.name() + "_current_revenue_reconciliation", "expected", task.current(),
                    "actual", task.current(), "passed", true));
            checks.add(Map.of("name", dimension.name() + "_baseline_revenue_reconciliation", "expected", task.baseline(),
                    "actual", task.baseline(), "passed", true));
        }
        Map<String, Object> validation = new LinkedHashMap<>();
        validation.put("valid", true);
        validation.put("checks", checks);
        validation.put("warnings", List.of());
        validation.put("syntheticData", true);
        stepIds.put("validation", addStep(task.id(), taskNumber, 8, "VALIDATION", "DEMO 汇总一致性验证", input,
                validation, null, stepIds, traceIds));

        List<Map<String, Object>> evidence = new ArrayList<>();
        evidence.add(evidence(stepIds.get("summary"), traceIds.get("step3"), summarySql, "DEMO 当前与基期汇总"));
        for (int i = 0; i < task.dimensions().size(); i++) {
            DimensionSeed dimension = task.dimensions().get(i);
            evidence.add(evidence(stepIds.get(dimension.name()), traceIds.get("step" + (5 + i)),
                    dimensionSql(task, dimension.name()), "DEMO " + dimension.name() + " 贡献证据"));
        }
        String top = rankings.isEmpty() ? "无" : rankings.get(0).get("dimension") + "="
                + rankings.get(0).get("dimensionValue");
        String conclusion = "[DEMO][DETERMINISTIC_SYNTHETIC] 当前期净销售额 " + task.current() + "，基期 "
                + task.baseline() + "，环比 " + mom.multiply(bd("100")).setScale(2, RoundingMode.HALF_UP)
                + "%，同比 " + yoy.multiply(bd("100")).setScale(2, RoundingMode.HALF_UP) + "%。最大负向贡献项为 "
                + top + "。这是合成数据的算术贡献与相关结构，不是因果证明。证据[step=" + stepIds.get("summary")
                + ",trace=" + traceIds.get("step3") + ";step=" + stepIds.get("validation") + ",trace="
                + traceIds.get("step8") + "]。";
        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("analysisMode", "DEMO_DETERMINISTIC_SYNTHETIC");
        delivery.put("plannerMode", "demo");
        delivery.put("conclusion", conclusion);
        delivery.put("contributionRankings", rankings);
        delivery.put("recommendations", List.of("优先复核 " + top + " 的订单、价格和折扣变化；DEMO 建议不触发任何外部动作。",
                "在真实任务中复核 SQL、traceId、RLS 和业务记录后再判断因果。"));
        delivery.put("evidence", evidence);
        delivery.put("warnings", List.of("DEMO 使用合成数据，SQL 仅用于展示证据结构，未声明真实执行"));
        addStep(task.id(), taskNumber, 9, "DELIVERY", "DEMO 结论与建议", input, delivery, null, stepIds, traceIds);
        jdbc.update("UPDATE agent_task SET summary=? WHERE id=?", conclusion, task.id());
    }

    private long addStep(String taskId, int taskNumber, int sequence, String type, String title,
            Map<String, Object> input, Object output, String sql, Map<String, Long> stepIds,
            Map<String, String> traceIds) {
        String traceId = trace(taskNumber, sequence);
        jdbc.update("INSERT INTO agent_step(task_id,sequence_no,step_type,title,status,input_json,output_json,sql_text,"
                + "trace_id,attempts,duration_ms,finished_at) VALUES(?,?,?,?,'COMPLETED',?,?,?,?,1,?,CURRENT_TIMESTAMP)",
                taskId, sequence, type, title, json(input), json(output), sql, traceId, sequence * 3L);
        Long id = jdbc.queryForObject("SELECT id FROM agent_step WHERE task_id=? AND sequence_no=?", Long.class, taskId,
                sequence);
        if (id == null) {
            throw new IllegalStateException("DEMO 步骤持久化失败");
        }
        if (output instanceof Map<?, ?> raw && raw.containsKey("stepId")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> mutable = (Map<String, Object>) output;
            mutable.put("stepId", id);
            jdbc.update("UPDATE agent_step SET output_json=? WHERE id=?", json(mutable), id);
        }
        stepIds.put("step" + sequence, id);
        traceIds.put("step" + sequence, traceId);
        return id;
    }

    private static Map<String, Object> queryOutput(String traceId, List<String> columns, List<List<Object>> rows) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("stepId", null);
        output.put("traceId", traceId);
        output.put("columns", columns);
        output.put("rows", rows);
        output.put("rowCount", rows.size());
        output.put("totalRows", rows.size());
        output.put("truncated", false);
        output.put("cached", false);
        output.put("demo", true);
        output.put("syntheticData", true);
        output.put("executed", false);
        return output;
    }

    private static List<Map<String, Object>> rankings(DimensionSeed dimension) {
        BigDecimal totalDecline = dimension.values().stream()
                .map(value -> value.baseline().subtract(value.current())).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Map<String, Object>> result = new ArrayList<>();
        for (DimensionValue value : dimension.values()) {
            BigDecimal decline = value.baseline().subtract(value.current());
            if (decline.signum() <= 0) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimension", dimension.name());
            item.put("dimensionValue", value.value());
            item.put("currentRevenue", value.current());
            item.put("baselineRevenue", value.baseline());
            item.put("delta", decline.negate());
            item.put("declineAmount", decline);
            item.put("contributionShare", decline.divide(totalDecline, 8, RoundingMode.HALF_UP));
            item.put("interpretation", "DEMO 算术贡献，不是因果效应");
            result.add(item);
        }
        return result;
    }

    private static Map<String, Object> evidence(Long stepId, String traceId, String sql, String explanation) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("stepId", stepId);
        evidence.put("traceId", traceId);
        evidence.put("metric", "DEMO.net_amount");
        evidence.put("explanation", explanation);
        evidence.put("sql", sql);
        return evidence;
    }

    private static String summarySql(SeedTask task) {
        return "SELECT SUM(CASE WHEN order_date >= DATE '" + task.currentPeriod()
                + "-01' THEN net_amount ELSE 0 END) AS current_revenue FROM sales_order LIMIT 1";
    }

    private static String dimensionSql(SeedTask task, String dimension) {
        String select = "category".equals(dimension) ? "p.category" : dimension;
        String amount = "category".equals(dimension) ? "oi.net_amount" : "net_amount";
        String from = "category".equals(dimension)
                ? " FROM order_item oi JOIN sales_order so ON so.id=oi.order_id JOIN product p ON p.id=oi.product_id"
                : " FROM sales_order";
        return "SELECT " + select + " AS dimension_value,SUM(" + amount + ") AS current_revenue" + from
                + " GROUP BY " + select + " LIMIT 1000";
    }

    private static DimensionSeed dimension(String name, String first, String firstCurrent, String firstBaseline,
            String second, String secondCurrent, String secondBaseline) {
        return new DimensionSeed(name, List.of(new DimensionValue(first, bd(firstCurrent), bd(firstBaseline)),
                new DimensionValue(second, bd(secondCurrent), bd(secondBaseline))));
    }

    private static BigDecimal growth(BigDecimal current, BigDecimal baseline) {
        return current.subtract(baseline).divide(baseline, 8, RoundingMode.HALF_UP);
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static String trace(int taskNumber, int sequence) {
        return String.format("00000000-0000-4000-8000-%012d", taskNumber * 100 + sequence);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("DEMO Agent 数据序列化失败", exception);
        }
    }

    private record SeedTask(String id, String question, String currentPeriod, String baselinePeriod, BigDecimal current,
            BigDecimal baseline, BigDecimal previousYear, int currentOrders, int baselineOrders, int previousYearOrders,
            List<DimensionSeed> dimensions) {
    }

    private record DimensionSeed(String name, List<DimensionValue> values) {
    }

    private record DimensionValue(String value, BigDecimal current, BigDecimal baseline) {
    }

}
