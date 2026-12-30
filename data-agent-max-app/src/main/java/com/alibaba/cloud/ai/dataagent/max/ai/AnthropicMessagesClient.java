/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/** Anthropic Messages transport, also used by compatible Kimi Coding and MiniMax endpoints. */
@Component
public class AnthropicMessagesClient implements ModelClient {

    static final String ANTHROPIC_VERSION = "2023-06-01";

    private final ObjectMapper objectMapper;
    private final SqlExtractor sqlExtractor;
    private final ModelCircuitBreaker circuitBreaker;

    public AnthropicMessagesClient(ObjectMapper objectMapper, SqlExtractor sqlExtractor,
            ModelCircuitBreaker circuitBreaker) {
        this.objectMapper = objectMapper;
        this.sqlExtractor = sqlExtractor;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public String chat(ModelConnection connection, String systemPrompt, String userPrompt) {
        if (connection == null || connection.apiKey() == null || connection.apiKey().isBlank()) {
            throw new ModelClientException("模型尚未配置 API 密钥，将使用本地规划器");
        }
        String key = connection.provider() + '|' + connection.model() + '|' + connection.baseUrl() + "|ANTHROPIC";
        circuitBreaker.beforeRequest(key);
        try {
            String content = send(connection, systemPrompt, userPrompt);
            circuitBreaker.onSuccess(key);
            return content;
        }
        catch (ModelClientException exception) {
            circuitBreaker.onFailure(key);
            throw exception;
        }
    }

    private String send(ModelConnection connection, String systemPrompt, String userPrompt) {
        int timeout = Math.max(1, Math.min(connection.timeoutSeconds(), 300));
        URI endpoint = endpoint(connection.baseUrl());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", connection.model());
        body.put("max_tokens", connection.maxTokens());
        body.put("temperature", connection.temperature());
        body.put("system", systemPrompt == null ? "" : systemPrompt);
        body.put("messages", List.of(Map.of("role", "user", "content", userPrompt == null ? "" : userPrompt)));
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(timeout))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("x-api-key", connection.apiKey())
                    .header("Authorization", "Bearer " + connection.apiKey())
                    .header("anthropic-version", ANTHROPIC_VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
        }
        catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new ModelClientException("无法构造模型请求，请检查模型地址和参数", exception);
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(10, timeout)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ModelClientException(httpError(response.statusCode()));
            }
            return sqlExtractor.extractAnthropicContent(response.body());
        }
        catch (java.net.http.HttpConnectTimeoutException exception) {
            throw new ModelClientException("连接模型服务超时，请检查网络或模型地址", exception);
        }
        catch (java.net.http.HttpTimeoutException exception) {
            throw new ModelClientException("模型服务在 " + timeout + " 秒内未响应，请稍后重试或切换模型", exception);
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ModelClientException("模型请求已中断", exception);
        }
        catch (IOException exception) {
            throw new ModelClientException("连接模型服务失败，请检查网络、地址或稍后重试", exception);
        }
    }

    static URI endpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new ModelClientException("模型 baseUrl 不能为空");
        }
        String normalized = baseUrl.trim().replaceAll("/+$", "");
        if (!normalized.endsWith("/messages")) {
            normalized += "/v1/messages";
        }
        URI uri;
        try {
            uri = URI.create(normalized);
        }
        catch (IllegalArgumentException exception) {
            throw new ModelClientException("模型 baseUrl 格式不正确", exception);
        }
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null) {
            throw new ModelClientException("模型 baseUrl 仅支持有效的 HTTP/HTTPS 地址");
        }
        boolean loopback = "localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost())
                || "::1".equals(uri.getHost());
        if ("http".equalsIgnoreCase(uri.getScheme()) && !loopback) {
            throw new ModelClientException("为保护 API Key，非本机模型地址必须使用 HTTPS");
        }
        return uri;
    }

    private static String httpError(int status) {
        return switch (status) {
            case 400 -> "模型服务拒绝了请求，请检查模型名称和参数";
            case 401, 403 -> "模型服务鉴权失败，请检查 API 密钥";
            case 404 -> "模型接口不存在，请检查 baseUrl 和模型名称";
            case 408 -> "模型服务响应超时，请稍后重试";
            case 429 -> "模型服务请求过于频繁或额度不足，请稍后重试";
            default -> status >= 500 ? "模型服务暂时不可用（HTTP " + status + "），请稍后重试"
                    : "模型请求失败（HTTP " + status + "）";
        };
    }

}
