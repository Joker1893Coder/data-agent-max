/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.cluster;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Minimal Cloudera Manager API v19 reader. It deliberately exposes no mutation API. */
@Component
public class ClusterManagerClient {

    private static final String API_V19 = "/api/v19";

    private final ObjectMapper objectMapper;

    private final HttpClient httpClient;

    private final Duration timeout;

    public ClusterManagerClient(ObjectMapper objectMapper,
            @Value("${max.cluster.manager.timeout-ms:5000}") long timeoutMs) {
        if (timeoutMs < 100 || timeoutMs > 60_000) {
            throw new IllegalArgumentException("CM 超时时间必须在 100 到 60000 毫秒之间");
        }
        this.objectMapper = objectMapper;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.timeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** HTTPS is mandatory except for literal loopback development endpoints. */
    public static String normalizeManagementUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (host == null || host.isBlank() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !("https".equals(scheme) || "http".equals(scheme))) {
                throw new IllegalArgumentException("管理地址必须是无凭据、查询参数或片段的 HTTP(S) 地址");
            }
            if ("http".equals(scheme) && !isLoopback(host)) {
                throw new IllegalArgumentException("非 loopback 的 Cloudera Manager 地址必须使用 HTTPS");
            }
            String path = uri.getPath() == null ? "" : uri.getPath().trim();
            while (path.endsWith("/") && !path.isEmpty()) {
                path = path.substring(0, path.length() - 1);
            }
            if (path.contains("..")) {
                throw new IllegalArgumentException("管理地址路径无效");
            }
            return new URI(scheme, null, host, uri.getPort(), path, null, null).toASCIIString();
        }
        catch (URISyntaxException | IllegalArgumentException exception) {
            if (exception instanceof IllegalArgumentException illegal) {
                throw illegal;
            }
            throw new IllegalArgumentException("管理地址格式无效");
        }
    }

    public ConnectionCheck test(Connection connection) {
        JsonNode response = get(connection, "/clusters");
        int clusters = items(response).size();
        return new ConnectionCheck("OK", "已通过 Cloudera Manager API v19 真实连接测试", clusters);
    }

    /** Fetch the complete snapshot before the caller opens its replacement transaction. */
    public ClusterSnapshot fetchSnapshot(Connection connection, String clusterName) {
        List<NodeSnapshot> nodes = new ArrayList<>();
        for (JsonNode host : items(get(connection, "/hosts"))) {
            nodes.add(host(host));
        }
        String encodedName = pathSegment(clusterName);
        List<ServiceSnapshot> services = new ArrayList<>();
        for (JsonNode service : items(get(connection, "/clusters/" + encodedName + "/services"))) {
            services.add(service(service));
        }
        return new ClusterSnapshot(nodes, services);
    }

    private JsonNode get(Connection connection, String path) {
        URI endpoint = URI.create(apiRoot(connection.managementUrl()) + path);
        String basic = connection.username() + ":" + connection.password();
        String authorization = Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Accept", "application/json").header("Authorization", "Basic " + authorization).GET().build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
        catch (java.net.http.HttpTimeoutException exception) {
            throw new ClusterManagerException("连接 Cloudera Manager 超时", exception);
        }
        catch (IOException exception) {
            throw new ClusterManagerException("无法连接 Cloudera Manager", exception);
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ClusterManagerException("Cloudera Manager 请求已中断", exception);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            String message = switch (status) {
                case 401 -> "Cloudera Manager 认证失败，请检查管理账号";
                case 403 -> "Cloudera Manager 拒绝了当前账号的只读请求";
                case 404 -> "Cloudera Manager API v19 路径不存在或集群名称不匹配";
                case 429 -> "Cloudera Manager 请求过于频繁，请稍后重试";
                default -> "Cloudera Manager 返回 HTTP " + status;
            };
            throw new ClusterManagerException(message);
        }
        try {
            return objectMapper.readTree(response.body());
        }
        catch (Exception exception) {
            throw new ClusterManagerException("Cloudera Manager 返回了无效 JSON", exception);
        }
    }

    private List<JsonNode> items(JsonNode response) {
        JsonNode items = response == null ? null : response.get("items");
        if (items == null || !items.isArray()) {
            throw new ClusterManagerException("Cloudera Manager 响应缺少 items 数组");
        }
        List<JsonNode> result = new ArrayList<>(items.size());
        items.forEach(result::add);
        return result;
    }

    private NodeSnapshot host(JsonNode host) {
        String hostname = requiredText(host, "hostname", 253);
        String roles = roles(host.get("roles"));
        Integer cores = optionalInt(host, "numCores", "cpuCores");
        BigDecimal memory = bytesToGb(host, "totalPhysMemBytes", "memoryBytes");
        BigDecimal disk = bytesToGb(host, "totalDiskBytes", "diskBytes");
        String status = firstText(host, "healthSummary", "status", "commissionState");
        String rack = firstText(host, "rackId", "rack");
        String agentVersion = firstText(host, "agentVersion");
        LocalDateTime heartbeat = dateTime(firstText(host, "lastHeartbeat"));
        boolean enabled = !host.path("maintenanceMode").asBoolean(false)
                && !"DECOMMISSIONED".equalsIgnoreCase(host.path("commissionState").asText());
        return new NodeSnapshot(hostname, bounded(roles, 500), bounded(status, 30), cores, memory, disk,
                bounded(rack, 120), bounded(agentVersion, 80), heartbeat, enabled);
    }

    private ServiceSnapshot service(JsonNode service) {
        String name = requiredText(service, "name", "serviceName", 120);
        String type = requiredText(service, "type", "serviceType", 80);
        String status = bounded(firstText(service, "healthSummary", "serviceState", "status"), 30);
        String version = bounded(firstText(service, "version"), 80);
        boolean ha = service.path("haEnabled").asBoolean(false) || service.path("ha").asBoolean(false);
        // Never persist raw CM configuration: it can contain credentials or sensitive endpoints.
        String config = "{\"source\":\"CM_API_V19\",\"rawConfigurationStored\":false}";
        return new ServiceSnapshot(name, type, status, version, ha, config);
    }

    private static String roles(JsonNode roles) {
        if (roles == null || !roles.isArray()) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (JsonNode role : roles) {
            String name = role.isTextual() ? role.asText() : firstText(role, "name", "roleName", "type");
            if (name != null && !name.isBlank()) {
                names.add(name.trim());
            }
        }
        return String.join(",", names);
    }

    private static String requiredText(JsonNode node, String first, String second, int max) {
        String value = firstText(node, first, second);
        if (value == null || value.isBlank()) {
            throw new ClusterManagerException("Cloudera Manager 快照缺少必要标识字段");
        }
        if (value.trim().length() > max) {
            throw new ClusterManagerException("Cloudera Manager 快照字段超出长度限制");
        }
        return value.trim();
    }

    private static String requiredText(JsonNode node, String field, int max) {
        return requiredText(node, field, field, max);
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && !value.isNull() && value.isValueNode()) {
                String text = value.asText();
                if (!text.isBlank()) {
                    return text.trim();
                }
            }
        }
        return null;
    }

    private static Integer optionalInt(JsonNode node, String... fields) {
        for (String field : fields) {
            if (node.path(field).isNumber()) {
                return node.path(field).intValue();
            }
        }
        return null;
    }

    private static BigDecimal bytesToGb(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.path(field);
            if (value.isNumber() && value.longValue() >= 0) {
                return BigDecimal.valueOf(value.longValue())
                        .divide(BigDecimal.valueOf(1024L * 1024L * 1024L), 2, RoundingMode.HALF_UP);
            }
        }
        return null;
    }

    private static LocalDateTime dateTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            if (value.endsWith("Z")) {
                return LocalDateTime.ofInstant(Instant.parse(value), ZoneOffset.UTC);
            }
            try {
                return OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
            }
            catch (java.time.format.DateTimeParseException ignored) {
                return LocalDateTime.parse(value);
            }
        }
        catch (java.time.format.DateTimeParseException exception) {
            return null;
        }
    }

    private static String bounded(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String apiRoot(String managementUrl) {
        String normalized = normalizeManagementUrl(managementUrl);
        return normalized.endsWith(API_V19) ? normalized : normalized + API_V19;
    }

    private static String pathSegment(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean isLoopback(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return "localhost".equals(normalized) || normalized.startsWith("127.") || "::1".equals(normalized)
                || "0:0:0:0:0:0:0:1".equals(normalized);
    }

    public record Connection(String managementUrl, String username, String password) {
        @Override
        public String toString() {
            return "Connection[managementUrl=" + managementUrl + ", username=***, password=***]";
        }
    }

    public record ConnectionCheck(String status, String message, int clusters) {
    }

    public record NodeSnapshot(String hostname, String roles, String status, Integer cpuCores, BigDecimal memoryGb,
            BigDecimal diskGb, String rack, String agentVersion, LocalDateTime lastHeartbeatAt, boolean enabled) {
    }

    public record ServiceSnapshot(String serviceName, String serviceType, String status, String version,
            boolean haEnabled, String configJson) {
    }

    public record ClusterSnapshot(List<NodeSnapshot> nodes, List<ServiceSnapshot> services) {
        public ClusterSnapshot {
            nodes = List.copyOf(nodes);
            services = List.copyOf(services);
        }
    }

    /** Message is safe for API responses; response bodies and URLs are never copied into it. */
    public static class ClusterManagerException extends RuntimeException {

        public ClusterManagerException(String safeMessage) {
            super(safeMessage);
        }

        public ClusterManagerException(String safeMessage, Throwable cause) {
            super(safeMessage, cause);
        }
    }

}
