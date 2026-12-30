/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final SecretCipher cipher;

    private final NotificationHttpClient http;

    private final Duration requestTimeout;

    public NotificationService(JdbcTemplate jdbc, ObjectMapper objectMapper, SecretCipher cipher,
            NotificationHttpClient http,
            @Value("${max.automation.notification-request-timeout-seconds:10}") int requestTimeoutSeconds) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.cipher = cipher;
        this.http = http;
        this.requestTimeout = Duration.ofSeconds(Math.max(1, Math.min(30, requestTimeoutSeconds)));
    }

    public PageResponse<NotificationChannelView> list(Integer page, Integer size) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        String ownerFilter = user.isAdmin() ? "" : " WHERE owner_id=" + user.id();
        Long totalValue = jdbc.queryForObject("SELECT COUNT(*) FROM notification_channel" + ownerFilter, Long.class);
        List<NotificationChannelView> items = jdbc.query("SELECT id,name,channel_type,endpoint_url,secret_secret,"
                + "owner_id,enabled,created_at,updated_at FROM notification_channel" + ownerFilter
                + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?", this::mapChannel, request.size(),
                request.offset());
        return PageResponse.of(items, request, totalValue == null ? 0 : totalValue);
    }

    public NotificationChannelView create(NotificationInput input) {
        CurrentUser user = AuthContext.current();
        String name = required(input == null ? null : input.name(), 160, "渠道名称");
        String type = channelType(input.channelType());
        String endpoint = input.endpointUrl() == null ? null : input.endpointUrl().trim();
        if (endpoint != null && endpoint.length() > 1000) {
            throw ApiException.badRequest("Webhook 地址不能超过 1000 字符");
        }
        if (endpoint != null && !endpoint.isBlank()) {
            validateEndpoint(endpoint);
        }
        String encryptedSecret = cipher.encrypt(input.secret());
        long id = insert("INSERT INTO notification_channel(name,channel_type,endpoint_url,secret_secret,owner_id,enabled) "
                + "VALUES(?,?,?,?,?,?)", name, type, blankToNull(endpoint), encryptedSecret, user.id(),
                !Boolean.FALSE.equals(input.enabled()));
        return channel(id);
    }

    public DeliveryView test(long channelId, boolean dryRun, String message) {
        CurrentUser user = AuthContext.current();
        ChannelRecord channel = requireOwned(channelId, user);
        return deliver(channel, dryRun, message, null);
    }

    /** Delivery failures are data, never a reason to change an already successful skill run. */
    public List<DeliveryView> notifySuccessfulRun(CurrentUser owner, long skillRunId, List<Long> channelIds,
            String summary) {
        if (channelIds == null || channelIds.isEmpty()) {
            return List.of();
        }
        List<DeliveryView> deliveries = new ArrayList<>();
        for (Long channelId : new LinkedHashSet<>(channelIds).stream().limit(20).toList()) {
            ChannelRecord channel = accessibleChannel(channelId, owner);
            if (channel == null) {
                continue;
            }
            try {
                deliveries.add(deliver(channel, false, "技能运行 #" + skillRunId + "：" + summary, skillRunId));
            }
            catch (RuntimeException exception) {
                deliveries.add(record(channelId, skillRunId, "FAILED", null,
                        "通知投递失败；技能查询结果不受影响", false, false));
            }
        }
        return List.copyOf(deliveries);
    }

    private DeliveryView deliver(ChannelRecord channel, boolean dryRun, String message, Long skillRunId) {
        long channelId = channel.id();
        if (!channel.enabled()) {
            return record(channelId, skillRunId, "CONFIG_REQUIRED", null, "渠道已停用，未发送网络请求", dryRun, false);
        }
        if (channel.endpointUrl() == null || channel.endpointUrl().isBlank()) {
            return record(channelId, skillRunId, "CONFIG_REQUIRED", null, "缺少通知 HTTP webhook 配置，未发送网络请求",
                    dryRun, false);
        }
        final URI endpoint;
        try {
            endpoint = validateEndpoint(channel.endpointUrl());
        }
        catch (RuntimeException exception) {
            return record(channelId, skillRunId, "FAILED", null, "Webhook 地址不符合安全策略，未发送网络请求", dryRun,
                    false);
        }
        if (dryRun) {
            return record(channelId, skillRunId, "DRY_RUN", null, "Dry run：配置有效，未发送网络请求", true, false);
        }
        String text = AutomationAccess.safeText(message, 4000, "Data Agent Max 通知测试");
        String payload = payload(channel.channelType(), text);
        try {
            String secret = cipher.decrypt(channel.secretSecret());
            NotificationHttpClient.HttpResult response = http.post(endpoint, payload, secret, requestTimeout);
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return record(channelId, skillRunId, "SUCCEEDED", response.statusCode(), "HTTP webhook 已返回成功响应",
                        false, true);
            }
            return record(channelId, skillRunId, "FAILED", response.statusCode(), "HTTP webhook 返回非成功状态码", false,
                    false);
        }
        catch (HttpTimeoutException exception) {
            return record(channelId, skillRunId, "FAILED", null, "HTTP webhook 请求超时", false, false);
        }
        catch (IOException exception) {
            return record(channelId, skillRunId, "FAILED", null, "HTTP webhook 网络请求失败", false, false);
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return record(channelId, skillRunId, "FAILED", null, "HTTP webhook 请求被中断", false, false);
        }
        catch (RuntimeException exception) {
            return record(channelId, skillRunId, "FAILED", null, "HTTP webhook 请求失败；详细错误已安全隐藏", false,
                    false);
        }
    }

    private DeliveryView record(long channelId, Long skillRunId, String status, Integer responseCode, String message,
            boolean dryRun, boolean delivered) {
        long id = insert("INSERT INTO notification_delivery(channel_id,skill_run_id,status,response_code,message,dry_run) "
                + "VALUES(?,?,?,?,?,?)", channelId, skillRunId, status, responseCode, message, dryRun);
        return new DeliveryView(id, channelId, skillRunId, status, responseCode, message, dryRun, delivered,
                LocalDateTime.now());
    }

    private ChannelRecord accessibleChannel(long id, CurrentUser user) {
        List<ChannelRecord> found = jdbc.query("SELECT id,endpoint_url,secret_secret,owner_id,enabled,channel_type "
                + "FROM notification_channel WHERE id=?", (rs, rowNum) -> new ChannelRecord(rs.getLong("id"),
                        rs.getString("endpoint_url"), rs.getString("secret_secret"), rs.getLong("owner_id"),
                        rs.getBoolean("enabled"), rs.getString("channel_type")), id);
        if (found.isEmpty() || !user.isAdmin() && found.get(0).ownerId() != user.id()) {
            return null;
        }
        return found.get(0);
    }

    private String payload(String channelType, String message) {
        Object body = switch (channelType) {
            case "DINGTALK", "WECOM" -> Map.of("msgtype", "text", "text", Map.of("content", message));
            case "FEISHU" -> Map.of("msg_type", "text", "content", Map.of("text", message));
            case "EMAIL_GATEWAY" -> Map.of("subject", "Data Agent Max notification", "message", message);
            default -> throw ApiException.badRequest("不支持的通知渠道类型");
        };
        try {
            return objectMapper.writeValueAsString(body);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("通知内容序列化失败", exception);
        }
    }

    private static URI validateEndpoint(String value) {
        final URI uri;
        try {
            uri = URI.create(value);
        }
        catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("Webhook 地址格式不正确");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (!uri.isAbsolute() || host == null || host.isBlank() || uri.getUserInfo() != null
                || uri.getFragment() != null || (!"https".equals(scheme) && !"http".equals(scheme))) {
            throw ApiException.badRequest("Webhook 必须使用 HTTPS；仅 loopback 测试地址允许 HTTP");
        }
        if ("http".equals(scheme) && !isLoopback(host)) {
            throw ApiException.badRequest("非 loopback 地址禁止使用 HTTP webhook");
        }
        return uri;
    }

    private static boolean isLoopback(String host) {
        String normalized = host;
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if ("localhost".equalsIgnoreCase(normalized) || "::1".equals(normalized)
                || "0:0:0:0:0:0:0:1".equals(normalized)) {
            return true;
        }
        if (!normalized.matches("[0-9.]+")) {
            return false;
        }
        String[] parts = normalized.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        try {
            if (Integer.parseInt(parts[0]) != 127) {
                return false;
            }
            for (String part : parts) {
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) {
                    return false;
                }
            }
            return true;
        }
        catch (NumberFormatException exception) {
            return false;
        }
    }

    private NotificationChannelView channel(long id) {
        List<NotificationChannelView> found = jdbc.query("SELECT id,name,channel_type,endpoint_url,secret_secret,"
                + "owner_id,enabled,created_at,updated_at FROM notification_channel WHERE id=?", this::mapChannel, id);
        if (found.isEmpty()) {
            throw ApiException.notFound("通知渠道不存在");
        }
        return found.get(0);
    }

    private ChannelRecord requireOwned(long id, CurrentUser user) {
        List<ChannelRecord> found = jdbc.query("SELECT id,endpoint_url,secret_secret,owner_id,enabled,channel_type "
                + "FROM notification_channel WHERE id=?", (rs, rowNum) -> new ChannelRecord(rs.getLong("id"),
                        rs.getString("endpoint_url"), rs.getString("secret_secret"), rs.getLong("owner_id"),
                        rs.getBoolean("enabled"), rs.getString("channel_type")), id);
        if (found.isEmpty()) {
            throw ApiException.notFound("通知渠道不存在");
        }
        ChannelRecord channel = found.get(0);
        if (!user.isAdmin() && channel.ownerId() != user.id()) {
            throw ApiException.forbidden("无权测试其他用户的通知渠道");
        }
        return channel;
    }

    private NotificationChannelView mapChannel(ResultSet rs, int rowNum) throws SQLException {
        String endpoint = rs.getString("endpoint_url");
        String secret = rs.getString("secret_secret");
        return new NotificationChannelView(rs.getLong("id"), rs.getString("name"), rs.getString("channel_type"),
                redactEndpoint(endpoint), endpoint != null && !endpoint.isBlank(), secret != null && !secret.isBlank(),
                rs.getLong("owner_id"), rs.getBoolean("enabled"), time(rs, "created_at"), time(rs, "updated_at"));
    }

    private static String redactEndpoint(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (host == null) {
                return "[configured]";
            }
            String port = uri.getPort() < 0 ? "" : ":" + uri.getPort();
            return uri.getScheme() + "://" + host + port + "/…";
        }
        catch (IllegalArgumentException exception) {
            return "[configured]";
        }
    }

    private static String channelType(String value) {
        String type = required(value, 40, "渠道类型").toUpperCase(Locale.ROOT).replace('-', '_');
        if ("WE_COM".equals(type)) {
            type = "WECOM";
        }
        if ("EMAIL".equals(type)) {
            type = "EMAIL_GATEWAY";
        }
        if (!List.of("DINGTALK", "FEISHU", "WECOM", "EMAIL_GATEWAY").contains(type)) {
            throw ApiException.badRequest("渠道类型仅支持 DINGTALK、FEISHU、WECOM、EMAIL_GATEWAY");
        }
        return type;
    }

    private static String required(String value, int max, String label) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > max) {
            throw ApiException.badRequest(label + "长度必须在 1 到 " + max + " 字符之间");
        }
        return normalized;
    }

    private long insert(String sql, Object... args) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, new String[] { "id" });
            for (int index = 0; index < args.length; index++) {
                ps.setObject(index + 1, args[index]);
            }
            return ps;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("数据库未返回通知记录 ID");
        }
        return keys.getKey().longValue();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }

    public record NotificationInput(String name, String channelType, String endpointUrl, String secret,
            Boolean enabled) {
    }

    public record NotificationChannelView(long id, String name, String channelType, String endpointUrl,
            boolean endpointConfigured, boolean secretConfigured, long ownerId, boolean enabled,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record DeliveryView(long id, long channelId, Long skillRunId, String status, Integer responseCode,
            String message, boolean dryRun, boolean delivered, LocalDateTime createdAt) {
    }

    private record ChannelRecord(long id, String endpointUrl, String secretSecret, long ownerId, boolean enabled,
            String channelType) {
    }

}
