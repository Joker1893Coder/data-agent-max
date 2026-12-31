/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsAnalyzer.Finding;
import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService.AlertView;
import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService.MetricView;
import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService.NodeStatus;
import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService.ReportData;
import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService.ServiceStatus;

/** Self-contained escaped HTML; no scripts, external assets or remote report rendering. */
final class ClusterOpsReportRenderer {

    private ClusterOpsReportRenderer() {
    }

    static String render(ReportData report) {
        StringBuilder html = new StringBuilder(16_384);
        html.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(report.demo() ? "[DEMO] " : "").append("集群巡检报告 - ")
                .append(escape(report.cluster().name())).append("</title><style>")
                .append("body{font-family:system-ui,sans-serif;margin:32px;color:#172033;line-height:1.5}")
                .append("h1,h2{color:#102a43}table{border-collapse:collapse;width:100%;margin:12px 0 24px}")
                .append("th,td{border:1px solid #bcccdc;padding:8px;text-align:left;vertical-align:top}")
                .append("th{background:#f0f4f8}.demo{background:#fff3bf;border:2px solid #f08c00;padding:12px}")
                .append(".critical{color:#c92a2a;font-weight:700}.warn{color:#e67700;font-weight:700}")
                .append("pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#f0f4f8;padding:10px}")
                .append("code{overflow-wrap:anywhere}@media print{body{margin:12px}}</style></head><body>");
        if (report.demo()) {
            html.append("<p class=\"demo\"><strong>DEMO 演示报告：</strong>指标、告警、诊断与健康分均为本地静态演示，"
                    + "不代表真实集群，也未发起任何外部采集。</p>");
        }
        html.append("<h1>").append(report.demo() ? "[DEMO] " : "").append("集群巡检报告</h1>")
                .append("<p><strong>集群：</strong>").append(escape(report.cluster().name())).append("（")
                .append(escape(report.cluster().clusterType())).append(" / ")
                .append(escape(report.cluster().environment())).append("）</p>")
                .append("<p><strong>分析窗口：</strong>").append(escape(report.windowStart())).append(" 至 ")
                .append(escape(report.windowEnd())).append("<br><strong>生成时间：</strong>")
                .append(escape(report.generatedAt())).append("<br><strong>触发方式：</strong>")
                .append(escape(report.triggerType())).append("</p>");

        html.append("<h2>健康概览</h2><p>状态：<strong>").append(escape(report.health().status()))
                .append("</strong>；分数：<strong>").append(escape(report.health().score())).append("</strong></p>")
                .append("<p>扣分证据：").append(escape(report.health().scorePenalties())).append("</p>");

        html.append("<h2>容量</h2>");
        if (report.capacity().isEmpty()) {
            html.append("<p>窗口内没有容量指标，不能据此判断容量正常。</p>");
        }
        else {
            html.append("<table><thead><tr><th>节点/服务</th><th>指标</th><th>数值</th><th>单位</th><th>时间</th><th>来源</th></tr></thead><tbody>");
            for (MetricView metric : report.capacity()) {
                html.append("<tr><td>").append(escape(target(metric))).append("</td><td>")
                        .append(escape(metric.metricName())).append("</td><td>").append(metric.value())
                        .append("</td><td>").append(escape(metric.unit())).append("</td><td>")
                        .append(escape(metric.recordedAt())).append("</td><td>").append(escape(metric.source()))
                        .append("</td></tr>");
            }
            html.append("</tbody></table>");
        }

        html.append("<h2>可用性</h2><p>指标可用性：")
                .append(escape(report.availability().metricAvailabilityPercent()))
                .append("%；注册快照可用性（非 SLA）：")
                .append(escape(report.availability().snapshotAvailabilityPercent())).append("%</p>")
                .append("<table><thead><tr><th>类型</th><th>名称</th><th>状态</th></tr></thead><tbody>");
        for (NodeStatus node : report.availability().nodes()) {
            html.append("<tr><td>节点</td><td>").append(escape(node.hostname())).append("</td><td>")
                    .append(escape(node.status())).append("</td></tr>");
        }
        for (ServiceStatus service : report.availability().services()) {
            html.append("<tr><td>服务</td><td>").append(escape(service.serviceName())).append("</td><td>")
                    .append(escape(service.status())).append("</td></tr>");
        }
        html.append("</tbody></table>");

        html.append("<h2>活动告警</h2>");
        if (report.activeAlerts().isEmpty()) {
            html.append("<p>无活动告警。</p>");
        }
        else {
            html.append("<table><thead><tr><th>级别</th><th>标题</th><th>指标/实测/阈值</th><th>证据</th></tr></thead><tbody>");
            for (AlertView alert : report.activeAlerts()) {
                html.append("<tr><td class=\"").append(severityClass(alert.severity())).append("\">")
                        .append(escape(alert.severity())).append("</td><td>").append(escape(alert.title()))
                        .append("</td><td>").append(escape(alert.metricName())).append(" / ")
                        .append(escape(alert.actualValue())).append(" / ").append(escape(alert.thresholdValue()))
                        .append("</td><td>").append(escape(alert.detail())).append("</td></tr>");
            }
            html.append("</tbody></table>");
        }

        html.append("<h2>诊断发现与证据</h2>");
        for (Finding finding : report.findings()) {
            html.append("<h3 class=\"").append(severityClass(finding.severity())).append("\">")
                    .append(escape(finding.severity())).append(" · ").append(escape(finding.title()))
                    .append("</h3><p>规则：<code>").append(escape(finding.code())).append("</code></p><pre>")
                    .append(escape(finding.evidence())).append("</pre>");
        }

        html.append("<h2>调优建议</h2><p>所有建议均需人工评审；确认建议不会应用任何变更。</p><ol>");
        for (Map<String, Object> recommendation : report.recommendations()) {
            html.append("<li>").append(escape(recommendation.get("recommendation"))).append("</li>");
        }
        html.append("</ol>");

        html.append("<h2>证据范围</h2><table><tbody>")
                .append(row("窗口指标样本", report.evidence().metricSampleCount()))
                .append(row("最新目标指标", report.evidence().latestMetricCount()))
                .append(row("分析被截断", report.evidence().truncated()))
                .append(row("指标 ID（最多 100 条）", report.evidence().metricIds()))
                .append(row("来源", report.evidence().sources()))
                .append(row("分析模式", report.evidence().analysisMode()))
                .append(row("仅使用已存指标", report.evidence().storedMetricsOnly()))
                .append(row("已确认根因", report.evidence().rootCauseConfirmed()))
                .append("</tbody></table><h3>静态阈值</h3><pre>")
                .append(escape(report.evidence().thresholds())).append("</pre>");

        html.append("<h2>限制</h2><ul>");
        for (String limitation : report.limitations()) {
            html.append("<li>").append(escape(limitation)).append("</li>");
        }
        html.append("</ul></body></html>");
        return html.toString();
    }

    private static String row(String label, Object value) {
        return "<tr><th>" + escape(label) + "</th><td>" + escape(value) + "</td></tr>";
    }

    private static String target(MetricView metric) {
        if (metric.nodeName() != null) {
            return metric.nodeName();
        }
        if (metric.serviceName() != null) {
            return metric.serviceName();
        }
        return metric.nodeId() == null ? "cluster" : "node-" + metric.nodeId();
    }

    private static String severityClass(String severity) {
        return "CRITICAL".equals(severity) ? "critical" : "WARN".equals(severity) ? "warn" : "";
    }

    private static String escape(Object value) {
        if (value == null) {
            return "未判定";
        }
        String text = String.valueOf(value);
        StringBuilder escaped = new StringBuilder(text.length() + 16);
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            switch (character) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&#39;");
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }

}
