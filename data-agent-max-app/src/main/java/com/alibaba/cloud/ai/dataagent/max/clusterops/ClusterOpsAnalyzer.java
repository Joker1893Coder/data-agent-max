/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.clusterops.ClusterOpsService.MetricView;

/** Explainable thresholds and co-observation only; this class never infers a root cause. */
final class ClusterOpsAnalyzer {

    private static final List<Rule> RULES = List.of(
            new Rule("node_cpu_usage_percent", "CPU_THRESHOLD", 80, 90, false,
                    "检查同节点高 CPU 进程与任务并发，先做只读定位，再评估限流或扩容"),
            new Rule("node_memory_usage_percent", "MEMORY_THRESHOLD", 85, 95, false,
                    "检查堆内外内存、缓存与异常任务；确认证据后再调整内存或容量"),
            new Rule("node_disk_usage_percent", "DISK_THRESHOLD", 85, 95, false,
                    "检查分区、日志保留和副本分布，按变更流程清理或扩容"),
            new Rule("service_availability_percent", "AVAILABILITY_THRESHOLD", 99, 95, true,
                    "检查服务实例、抓取目标和近期变更；先恢复可用性再评估容量"),
            new Rule("node_availability_percent", "AVAILABILITY_THRESHOLD", 99, 95, true,
                    "核对节点心跳和采集目标，区分节点故障与监控链路故障"),
            new Rule("service_error_rate_percent", "ERROR_RATE_THRESHOLD", 5, 10, false,
                    "按同一时间窗检查错误日志与调用链，确认错误类型后再调优"),
            new Rule("heap_usage_percent", "HEAP_THRESHOLD", 85, 95, false,
                    "检查 GC、堆使用与内存压力证据，不直接自动修改堆参数"),
            new Rule("disk_io_utilization_percent", "DISK_IO_THRESHOLD", 80, 95, false,
                    "关联磁盘延迟、吞吐与任务读写，确认瓶颈后再调整 IO 配置"),
            new Rule("target_up", "SCRAPE_TARGET_DOWN", 1, 1, true,
                    "检查 Prometheus 抓取目标、网络与 exporter；up=0 不等同于已证明业务服务宕机"));

    private ClusterOpsAnalyzer() {
    }

    static List<Finding> analyze(List<MetricView> latestMetrics, Map<Long, Integer> nodeCores) {
        if (latestMetrics.isEmpty()) {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("metricSamples", 0);
            evidence.put("rootCauseConfirmed", false);
            evidence.put("limitation", "时间窗内没有指标，不能判断健康状态或根因");
            return List.of(new Finding("INSUFFICIENT_DATA", "INFO", "监控证据不足",
                    "配置真实只读采集或显式写入有界指标后重新诊断；不要用空数据推断正常", evidence));
        }
        List<Finding> findings = new ArrayList<>();
        for (MetricView metric : latestMetrics) {
            Finding finding = evaluate(metric);
            if (finding != null) {
                findings.add(finding);
            }
        }
        Map<String, MetricView> cpuByNode = new LinkedHashMap<>();
        Map<String, MetricView> loadByNode = new LinkedHashMap<>();
        for (MetricView metric : latestMetrics) {
            if (metric.nodeId() == null) {
                continue;
            }
            String key = String.valueOf(metric.nodeId());
            if ("node_cpu_usage_percent".equals(metric.metricName()) && metric.value() >= 80) {
                cpuByNode.put(key, metric);
            }
            if ("node_load1".equals(metric.metricName())) {
                loadByNode.put(key, metric);
            }
        }
        for (Map.Entry<String, MetricView> entry : cpuByNode.entrySet()) {
            MetricView load = loadByNode.get(entry.getKey());
            if (load == null) {
                continue;
            }
            long nodeId = Long.parseLong(entry.getKey());
            Integer cores = nodeCores.get(nodeId);
            if (cores == null || cores <= 0) {
                continue;
            }
            double warningLoad = cores * 1.5d;
            if (load.value() < warningLoad) {
                continue;
            }
            MetricView cpu = entry.getValue();
            String severity = cpu.value() >= 90 && load.value() >= cores * 2d ? "CRITICAL" : "WARN";
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("relationship", "CO_OBSERVED");
            evidence.put("causality", "NOT_ESTABLISHED");
            evidence.put("rootCauseConfirmed", false);
            evidence.put("nodeId", nodeId);
            evidence.put("cpu", evidence(cpu, "CPU_PRESENT", 80));
            evidence.put("load1", evidence(load, "LOAD_PER_CORE_PRESENT", warningLoad));
            evidence.put("cpuCores", cores);
            evidence.put("explanation", "同一节点在同一分析窗口同时出现高 CPU 与高负载，只表示相关性，不证明因果或根因");
            findings.add(new Finding("CPU_LOAD_CORRELATION", severity,
                    "CPU 与负载共同升高：" + target(cpu),
                    "对照进程、任务队列和 IO 等待证据进行只读核查；确认瓶颈后再评审调参或扩容", evidence));
        }
        return List.copyOf(findings);
    }

    static Finding evaluate(MetricView metric) {
        String name = metric.metricName().toLowerCase(Locale.ROOT);
        for (Rule rule : RULES) {
            if (!rule.metricName().equals(name)) {
                continue;
            }
            boolean critical = rule.lowerIsBad() ? metric.value() < rule.critical()
                    : metric.value() >= rule.critical();
            boolean warning = rule.lowerIsBad() ? metric.value() < rule.warning()
                    : metric.value() >= rule.warning();
            if (!critical && !warning) {
                return null;
            }
            String severity = critical ? "CRITICAL" : "WARN";
            double threshold = critical ? rule.critical() : rule.warning();
            return new Finding(rule.code(), severity, title(rule, metric), rule.recommendation(),
                    evidence(metric, rule.code(), threshold));
        }
        return null;
    }

    static String alertTitle(MetricView metric) {
        String name = metric.metricName().toLowerCase(Locale.ROOT);
        for (Rule rule : RULES) {
            if (rule.metricName().equals(name)) {
                return title(rule, metric);
            }
        }
        return null;
    }

    private static String title(Rule rule, MetricView metric) {
        return switch (rule.code()) {
                case "CPU_THRESHOLD" -> "CPU 使用率越限：" + target(metric);
                case "MEMORY_THRESHOLD" -> "内存使用率越限：" + target(metric);
                case "DISK_THRESHOLD" -> "磁盘使用率越限：" + target(metric);
                case "SCRAPE_TARGET_DOWN" -> "Prometheus 抓取目标不可用：" + target(metric);
                case "AVAILABILITY_THRESHOLD" -> "可用性低于阈值：" + target(metric);
                case "ERROR_RATE_THRESHOLD" -> "服务错误率越限：" + target(metric);
                case "HEAP_THRESHOLD" -> "堆内存使用率越限：" + target(metric);
                default -> "磁盘 IO 饱和度越限：" + target(metric);
        };
    }

    static Map<String, Object> thresholdEvidence() {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Rule rule : RULES) {
            result.put(rule.metricName(), Map.of("warning", rule.warning(), "critical", rule.critical(), "lowerIsBad",
                    rule.lowerIsBad()));
        }
        result.put("node_load1", Map.of("correlationWarningPerCore", 1.5, "correlationCriticalPerCore", 2.0));
        return result;
    }

    private static Map<String, Object> evidence(MetricView metric, String rule, double threshold) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("rule", rule);
        evidence.put("metricId", metric.id());
        evidence.put("metricName", metric.metricName());
        evidence.put("nodeId", metric.nodeId());
        evidence.put("nodeName", metric.nodeName());
        evidence.put("serviceName", metric.serviceName());
        evidence.put("actualValue", metric.value());
        evidence.put("thresholdValue", threshold);
        evidence.put("unit", metric.unit());
        evidence.put("recordedAt", metric.recordedAt());
        evidence.put("source", metric.source());
        evidence.put("rootCauseConfirmed", false);
        return evidence;
    }

    private static String target(MetricView metric) {
        String target;
        if (metric.nodeName() != null && !metric.nodeName().isBlank()) {
            target = metric.nodeName();
        }
        else if (metric.serviceName() != null && !metric.serviceName().isBlank()) {
            target = metric.serviceName();
        }
        else {
            target = metric.nodeId() == null ? "cluster-" + metric.clusterId() : "node-" + metric.nodeId();
        }
        if (target.length() <= 120) {
            return target;
        }
        return target.substring(0, 110) + "#" + Integer.toHexString(target.hashCode());
    }

    private record Rule(String metricName, String code, double warning, double critical, boolean lowerIsBad,
            String recommendation) {
    }

    record Finding(String code, String severity, String title, String recommendation, Map<String, Object> evidence) {
        Finding {
            evidence = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
        }
    }

}
