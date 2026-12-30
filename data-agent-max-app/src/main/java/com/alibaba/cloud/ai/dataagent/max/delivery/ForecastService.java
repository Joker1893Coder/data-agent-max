/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.query.QueryExecutionService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Bounded least-squares extrapolation over actual, RLS-filtered monthly revenue. */
@Service
public class ForecastService {

    public static final String METHOD = "STATISTICAL_FORECAST";

    private static final int HISTORY_MONTHS = 24;

    private static final int MIN_NON_ZERO_POINTS = 6;

    private static final String MONTHLY_REVENUE_SQL = "SELECT FORMATDATETIME(order_date,'yyyy-MM') AS \"month\","
            + "SUM(net_amount) AS revenue FROM sales_order "
            + "WHERE order_date >= DATEADD('MONTH',-23,(SELECT DATE_TRUNC('MONTH',MAX(order_date)) FROM sales_order)) "
            + "AND order_date < DATEADD('MONTH',1,(SELECT DATE_TRUNC('MONTH',MAX(order_date)) FROM sales_order)) "
            + "GROUP BY FORMATDATETIME(order_date,'yyyy-MM') ORDER BY \"month\" LIMIT 24";

    private final JdbcTemplate jdbc;

    private final QueryExecutionService queries;

    public ForecastService(JdbcTemplate jdbc, QueryExecutionService queries) {
        this.jdbc = jdbc;
        this.queries = queries;
    }

    public ForecastResponse forecast(String taskId, int months) {
        return forecast(taskId, months, null, AuthContext.current());
    }

    public ForecastResponse forecast(String taskId, int months, String requestedDomain, CurrentUser user) {
        if (months < 1 || months > 6) {
            throw ApiException.badRequest("预测月数必须在 1 到 6 之间");
        }
        TaskAccess task = findTask(taskId, user);
        if (requestedDomain != null && !requestedDomain.isBlank()
                && !task.domainCode().equals(requestedDomain.trim())) {
            throw ApiException.badRequest("domainCode 与任务所属域不一致");
        }
        QueryExecutionService.QueryResult result = queries.execute(MONTHLY_REVENUE_SQL, user,
                "交付中心统计预测：最近24个月实际营收，taskId=" + task.id(), METHOD, HISTORY_MONTHS);
        List<ActualMonth> actual = actualMonths(result);
        long nonZero = actual.stream().filter(point -> point.value() != 0D).count();
        if (nonZero < MIN_NON_ZERO_POINTS) {
            throw ApiException.badRequest("实际营收数据不足：最近24个月至少需要 6 个非零实际点，当前只有 " + nonZero
                    + " 个");
        }
        List<ForecastPoint> forecast = regress(actual, months);
        List<ForecastPoint> actualPoints = actual.stream()
                .map(point -> new ForecastPoint(point.month().toString(), point.value())).toList();
        return new ForecastResponse(task.id(), months, task.domainCode(), METHOD, result.traceId(), actualPoints,
                forecast, List.of(
                        "实际点来自 sales_order.net_amount 按月求和，窗口为 RLS 范围内最新自然月及之前 23 个月。",
                        "使用普通最小二乘线性回归，横轴为自首个实际月份起经过的自然月数。",
                        "缺失月份不补零，零营收点保留；至少需要 6 个非零实际点。",
                        "预测从最新实际月份之后第 1 个月开始，仅外推请求的 1 至 6 个月，不人为截断负值。",
                        "结果仅为统计外推，不代表业务因果或未来承诺；最新自然月可能是不完整月份。"));
    }

    private TaskAccess findTask(String taskId, CurrentUser user) {
        if (taskId == null || taskId.isBlank() || taskId.length() > 36) {
            throw ApiException.badRequest("taskId 格式不正确");
        }
        List<TaskAccess> tasks = jdbc.query("SELECT id,user_id,domain_code,status FROM agent_task WHERE id=?",
                (rs, rowNum) -> new TaskAccess(rs.getString("id"), rs.getLong("user_id"),
                        rs.getString("domain_code"), rs.getString("status")), taskId);
        if (tasks.isEmpty()) {
            throw ApiException.notFound("Agent 任务不存在");
        }
        TaskAccess task = tasks.get(0);
        if (!user.isAdmin() && !user.id().equals(task.userId())) {
            throw ApiException.forbidden("无权使用其他用户的 Agent 任务进行预测");
        }
        if (!"SUCCEEDED".equals(task.status())) {
            throw ApiException.badRequest("仅已成功完成的 Agent 任务可以用于统计预测");
        }
        return task;
    }

    private List<ActualMonth> actualMonths(QueryExecutionService.QueryResult result) {
        List<ActualMonth> points = new ArrayList<>();
        for (List<Object> row : result.rows()) {
            if (row.size() < 2 || !(row.get(1) instanceof Number number)) {
                throw ApiException.badRequest("实际营收查询结果格式不完整");
            }
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                throw ApiException.badRequest("实际营收包含非有限数值，无法进行统计预测");
            }
            points.add(new ActualMonth(month(row.get(0)), value));
        }
        points.sort(Comparator.comparing(ActualMonth::month));
        return List.copyOf(points);
    }

    private YearMonth month(Object value) {
        try {
            if (value instanceof LocalDate date) {
                return YearMonth.from(date);
            }
            if (value instanceof LocalDateTime dateTime) {
                return YearMonth.from(dateTime);
            }
            if (value != null) {
                String text = value.toString();
                return text.length() >= 10 ? YearMonth.parse(text.substring(0, 7)) : YearMonth.parse(text);
            }
        }
        catch (DateTimeParseException ex) {
            throw ApiException.badRequest("实际营收月份格式不正确");
        }
        throw ApiException.badRequest("实际营收月份不能为空");
    }

    private List<ForecastPoint> regress(List<ActualMonth> actual, int months) {
        YearMonth origin = actual.get(0).month();
        YearMonth latest = actual.get(actual.size() - 1).month();
        double meanX = 0;
        double meanY = 0;
        for (ActualMonth point : actual) {
            meanX += ChronoUnit.MONTHS.between(origin, point.month());
            meanY += point.value();
        }
        meanX /= actual.size();
        meanY /= actual.size();
        double numerator = 0;
        double denominator = 0;
        for (ActualMonth point : actual) {
            double deltaX = ChronoUnit.MONTHS.between(origin, point.month()) - meanX;
            numerator += deltaX * (point.value() - meanY);
            denominator += deltaX * deltaX;
        }
        if (!Double.isFinite(numerator) || !Double.isFinite(denominator) || denominator <= 0) {
            throw ApiException.badRequest("实际月份或数值范围不足，无法形成有限线性预测");
        }
        double slope = numerator / denominator;
        double intercept = meanY - slope * meanX;
        List<ForecastPoint> forecast = new ArrayList<>(months);
        for (int offset = 1; offset <= months; offset++) {
            YearMonth month = latest.plusMonths(offset);
            double x = ChronoUnit.MONTHS.between(origin, month);
            double value = intercept + slope * x;
            if (!Double.isFinite(value)) {
                throw ApiException.badRequest("实际数值范围过大，无法形成有限预测");
            }
            forecast.add(new ForecastPoint(month.toString(), value));
        }
        return List.copyOf(forecast);
    }

    private record TaskAccess(String id, long userId, String domainCode, String status) {
    }

    private record ActualMonth(YearMonth month, double value) {
    }

    public record ForecastPoint(String month, double value) {
    }

    public record ForecastResponse(String taskId, int months, String domainCode, String method, String traceId,
            List<ForecastPoint> actualPoints, List<ForecastPoint> forecastPoints, List<String> assumptions) {

        public ForecastResponse {
            actualPoints = List.copyOf(actualPoints);
            forecastPoints = List.copyOf(forecastPoints);
            assumptions = List.copyOf(assumptions);
        }
    }
}
