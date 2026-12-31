/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded, read-only Prometheus instant-vector client with no redirect support. */
@Component
public class PrometheusClient {

    static final int MAX_SAMPLES = 500;

    private static final int MAX_SAMPLES_PER_QUERY = 150;

    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private final ObjectMapper objectMapper;

    private final HttpClient httpClient;

    private final Duration timeout;

    public PrometheusClient(ObjectMapper objectMapper,
            @Value("${max.cluster-ops.prometheus-timeout-ms:5000}") long timeoutMs) {
        if (timeoutMs < 100 || timeoutMs > 60_000) {
            throw new IllegalArgumentException("Prometheus 超时时间必须在 100 到 60000 毫秒之间");
        }
        this.objectMapper = objectMapper;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.timeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** HTTPS is mandatory except for literal loopback development endpoints. */
    public static String normalizeEndpointUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Prometheus 地址不能为空");
        }
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (host == null || host.isBlank() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !("https".equals(scheme) || "http".equals(scheme))) {
                throw new IllegalArgumentException("Prometheus 地址必须是无凭据、查询参数或片段的 HTTP(S) 地址");
            }
            if ("http".equals(scheme) && !isLoopback(host)) {
                throw new IllegalArgumentException("非 loopback 的 Prometheus 地址必须使用 HTTPS");
            }
            String path = uri.getPath() == null ? "" : uri.getPath().trim();
            if (path.chars().anyMatch(Character::isISOControl) || path.contains("\\")
                    || List.of(path.split("/")).contains("..")) {
                throw new IllegalArgumentException("Prometheus 地址路径无效");
            }
            while (path.endsWith("/") && !path.isEmpty()) {
                path = path.substring(0, path.length() - 1);
            }
            return new URI(scheme, null, host, uri.getPort(), path, null, null).toASCIIString();
        }
        catch (URISyntaxException exception) {
            throw new IllegalArgumentException("Prometheus 地址格式无效");
        }
    }

    /** Fetches all allow-listed queries before the caller persists any sample. */
    public QueryResult collect(Connection connection) {
        List<Sample> samples = new ArrayList<>();
        int completedQueries = 0;
        for (QuerySpec spec : QuerySpec.values()) {
            JsonNode root = get(connection, spec);
            JsonNode result = root.path("data").path("result");
            if (!"success".equals(root.path("status").asText()) || !result.isArray()
                    || !"vector".equals(root.path("data").path("resultType").asText())) {
                throw new PrometheusException("Prometheus 响应缺少成功的 instant vector 结果");
            }
            if (result.size() > MAX_SAMPLES_PER_QUERY || samples.size() + result.size() > MAX_SAMPLES) {
                throw new PrometheusException("Prometheus 返回样本超过采集上限");
            }
            for (JsonNode item : result) {
                samples.add(sample(spec, item));
            }
            completedQueries++;
        }
        return new QueryResult(completedQueries, samples);
    }

    private JsonNode get(Connection connection, QuerySpec spec) {
        String query = URLEncoder.encode(spec.promql(), StandardCharsets.UTF_8);
        URI uri = URI.create(connection.endpointUrl() + "/api/v1/query?query=" + query);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(this.timeout)
                .header("Accept", "application/json").header("Cache-Control", "no-cache").GET();
        if (connection.username() != null && connection.password() != null) {
            String basic = connection.username() + ":" + connection.password();
            builder.header("Authorization",
                    "Basic " + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8)));
        }
        HttpResponse<byte[]> response;
        try {
            response = this.httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        }
        catch (java.net.http.HttpTimeoutException exception) {
            throw new PrometheusException("连接 Prometheus 超时", exception);
        }
        catch (IOException exception) {
            throw new PrometheusException("无法连接 Prometheus", exception);
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PrometheusException("Prometheus 请求已中断", exception);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            // Do not copy a response body, URL or credentials into the safe error.
            String message = switch (status) {
                case 401 -> "Prometheus 认证失败，请检查只读凭据";
                case 403 -> "Prometheus 拒绝了当前账号的只读请求";
                case 404 -> "Prometheus query API 路径不存在";
                case 429 -> "Prometheus 请求过于频繁，请稍后重试";
                default -> "Prometheus 返回 HTTP " + status;
            };
            throw new PrometheusException(message);
        }
        try {
            byte[] bytes = response.body();
            if (bytes.length > MAX_RESPONSE_BYTES) {
                throw new PrometheusException("Prometheus 响应超过大小上限");
            }
            return this.objectMapper.readTree(bytes);
        }
        catch (PrometheusException exception) {
            throw exception;
        }
        catch (Exception exception) {
            throw new PrometheusException("Prometheus 返回了无效或过大的 JSON", exception);
        }
    }

    private static Sample sample(QuerySpec spec, JsonNode item) {
        JsonNode labels = item.path("metric");
        JsonNode value = item.path("value");
        if (!labels.isObject() || !value.isArray() || value.size() != 2 || !value.get(1).isTextual()) {
            throw new PrometheusException("Prometheus 样本格式无效");
        }
        final double actual;
        final LocalDateTime recordedAt;
        try {
            actual = Double.parseDouble(value.get(1).asText());
            long epochMillis = new BigDecimal(value.get(0).asText()).movePointRight(3).longValueExact();
            recordedAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC);
        }
        catch (RuntimeException exception) {
            throw new PrometheusException("Prometheus 样本时间或数值无效", exception);
        }
        if (!Double.isFinite(actual)) {
            throw new PrometheusException("Prometheus 样本数值必须有限");
        }
        String instance = label(labels, "instance", "hostname", "node");
        String service = label(labels, "service_name", "service", "job");
        return new Sample(spec.metricName(), actual, spec.unit(), bounded(instance, 253), bounded(service, 120),
                recordedAt);
    }

    private static String label(JsonNode labels, String... names) {
        for (String name : names) {
            JsonNode value = labels.get(name);
            if (value != null && value.isValueNode() && !value.asText().isBlank()) {
                return value.asText().trim();
            }
        }
        return null;
    }

    private static String bounded(String value, int max) {
        if (value == null) {
            return null;
        }
        if (value.length() > max) {
            throw new PrometheusException("Prometheus 样本标签超过长度上限");
        }
        return value;
    }

    private static boolean isLoopback(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return "localhost".equals(normalized) || normalized.startsWith("127.") || "::1".equals(normalized)
                || "0:0:0:0:0:0:0:1".equals(normalized);
    }

    private enum QuerySpec {
        CPU("node_cpu_usage_percent", "percent",
                "100 * (1 - avg by (instance) (rate(node_cpu_seconds_total{mode=\"idle\"}[5m])))"),
        MEMORY("node_memory_usage_percent", "percent",
                "100 * (1 - (node_memory_MemAvailable_bytes / node_memory_MemTotal_bytes))"),
        DISK("node_disk_usage_percent", "percent",
                "100 * (1 - (node_filesystem_avail_bytes{fstype!~\"tmpfs|overlay|squashfs\"} / "
                        + "node_filesystem_size_bytes{fstype!~\"tmpfs|overlay|squashfs\"}))"),
        LOAD("node_load1", "ratio", "node_load1"),
        UP("target_up", "ratio", "up");

        private final String metricName;

        private final String unit;

        private final String promql;

        QuerySpec(String metricName, String unit, String promql) {
            this.metricName = metricName;
            this.unit = unit;
            this.promql = promql;
        }

        String metricName() {
            return this.metricName;
        }

        String unit() {
            return this.unit;
        }

        String promql() {
            return this.promql;
        }
    }

    public record Connection(String endpointUrl, String username, String password) {
        public Connection {
            endpointUrl = normalizeEndpointUrl(endpointUrl);
        }

        @Override
        public String toString() {
            return "Connection[endpointUrl=" + this.endpointUrl + ", username=***, password=***]";
        }
    }

    public record Sample(String metricName, double value, String unit, String instance, String serviceName,
            LocalDateTime recordedAt) {
    }

    public record QueryResult(int queryCount, List<Sample> samples) {
        public QueryResult {
            samples = List.copyOf(samples);
        }
    }

    /** Message is safe for API responses; remote response bodies are never copied. */
    public static class PrometheusException extends RuntimeException {
        public PrometheusException(String safeMessage) {
            super(safeMessage);
        }

        public PrometheusException(String safeMessage, Throwable cause) {
            super(safeMessage, cause);
        }
    }

}
