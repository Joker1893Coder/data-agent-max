/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.DataScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class DashboardService {

    private final JdbcTemplate jdbc;

    public DashboardService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> summary(CurrentUser user) {
        String scope = DataScope.regionPredicate(user, "o");
        Map<String, Object> totals = jdbc.queryForMap("SELECT COALESCE(SUM(o.net_amount),0) AS revenue, "
                + "COUNT(*) AS orders, COUNT(DISTINCT o.customer_id) AS customers, "
                + "COALESCE(AVG(o.net_amount),0) AS \"averageOrderValue\" FROM sales_order o WHERE " + scope);
        Map<String, Object> comparison = jdbc.queryForMap("WITH bounds AS (SELECT MAX(order_date) AS max_date "
                + "FROM sales_order o WHERE " + scope + ") SELECT "
                + "COALESCE(SUM(CASE WHEN o.order_date > DATEADD('DAY',-30,b.max_date) THEN o.net_amount ELSE 0 END),0) "
                + "AS current_revenue, COALESCE(SUM(CASE WHEN o.order_date <= DATEADD('DAY',-30,b.max_date) "
                + "AND o.order_date > DATEADD('DAY',-60,b.max_date) THEN o.net_amount ELSE 0 END),0) AS previous_revenue, "
                + "SUM(CASE WHEN o.order_date > DATEADD('DAY',-30,b.max_date) THEN 1 ELSE 0 END) AS current_orders, "
                + "SUM(CASE WHEN o.order_date <= DATEADD('DAY',-30,b.max_date) "
                + "AND o.order_date > DATEADD('DAY',-60,b.max_date) THEN 1 ELSE 0 END) AS previous_orders "
                + "FROM sales_order o CROSS JOIN bounds b WHERE " + scope);
        List<Map<String, Object>> trend = jdbc.queryForList("SELECT FORMATDATETIME(o.order_date,'yyyy-MM') AS \"month\", "
                + "SUM(o.net_amount) AS revenue FROM sales_order o WHERE " + scope
                + " GROUP BY FORMATDATETIME(o.order_date,'yyyy-MM') ORDER BY \"month\" DESC LIMIT 12").reversed();
        List<Map<String, Object>> regions = jdbc.queryForList("SELECT o.region, SUM(o.net_amount) AS revenue, "
                + "COUNT(*) AS orders FROM sales_order o WHERE " + scope
                + " GROUP BY o.region ORDER BY revenue DESC");
        List<Map<String, Object>> channels = jdbc.queryForList("SELECT o.channel, SUM(o.net_amount) AS revenue "
                + "FROM sales_order o WHERE " + scope + " GROUP BY o.channel ORDER BY revenue DESC");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("revenue", totals.get("revenue"));
        result.put("orders", totals.get("orders"));
        result.put("customers", totals.get("customers"));
        result.put("averageOrderValue", totals.get("averageOrderValue"));
        result.put("revenueGrowth", growth(comparison.get("current_revenue"), comparison.get("previous_revenue")));
        result.put("orderGrowth", growth(comparison.get("current_orders"), comparison.get("previous_orders")));
        result.put("queryCount", queryCount(user));
        result.put("activeUsers", user.role().equals("ADMIN")
                ? jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enabled=TRUE", Long.class) : 1);
        result.put("trendRows", trend);
        result.put("regionRows", regions);
        result.put("channelRows", channels);
        result.put("recentAudits", recentAudits(user));
        return result;
    }

    private BigDecimal growth(Object current, Object previous) {
        BigDecimal now = decimal(current);
        BigDecimal before = decimal(previous);
        if (before.signum() == 0) {
            return now.signum() == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(100);
        }
        return now.subtract(before).multiply(BigDecimal.valueOf(100)).divide(before, 2, RoundingMode.HALF_UP);
    }

    private BigDecimal decimal(Object value) {
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }

    private Long queryCount(CurrentUser user) {
        if (user.role().equals("ADMIN")) {
            return jdbc.queryForObject("SELECT COUNT(*) FROM query_audit", Long.class);
        }
        return jdbc.queryForObject("SELECT COUNT(*) FROM query_audit WHERE user_id=?", Long.class, user.id());
    }

    private List<Map<String, Object>> recentAudits(CurrentUser user) {
        String where = user.role().equals("ADMIN") ? "" : " WHERE user_id=" + user.id();
        return jdbc.queryForList("SELECT trace_id AS \"traceId\",status,row_count AS \"rowCount\","
                + "duration_ms AS \"durationMs\",created_at AS \"createdAt\",LEFT(question,160) AS question "
                + "FROM query_audit" + where + " ORDER BY id DESC LIMIT 6");
    }
}
