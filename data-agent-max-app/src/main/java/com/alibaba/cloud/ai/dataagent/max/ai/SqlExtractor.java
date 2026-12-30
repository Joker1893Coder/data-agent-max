/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/** Extracts chat content and the model's SQL-only JSON without evaluating arbitrary text. */
@Component
public class SqlExtractor {

    private final ObjectMapper objectMapper;

    public SqlExtractor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String extractChatContent(String responseBody) {
        JsonNode root = readTree(responseBody, "模型响应不是有效 JSON");
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new ModelClientException("模型响应缺少 choices 内容");
        }
        JsonNode content = choices.get(0).path("message").path("content");
        if (content.isTextual()) {
            return content.asText();
        }
        if (content.isArray()) {
            StringBuilder text = new StringBuilder();
            for (JsonNode item : content) {
                if (item.hasNonNull("text")) {
                    text.append(item.path("text").asText());
                }
            }
            if (!text.isEmpty()) {
                return text.toString();
            }
        }
        throw new ModelClientException("模型响应缺少 message.content");
    }

    public ModelOutput extractPlan(String content) {
        String cleaned = stripCodeFence(content).trim();
        if (!cleaned.startsWith("{")) {
            int start = cleaned.indexOf('{');
            int end = cleaned.lastIndexOf('}');
            if (start >= 0 && end > start) {
                cleaned = cleaned.substring(start, end + 1);
            }
        }
        JsonNode root = readTree(cleaned, "模型未按要求只返回 SQL JSON");
        if (!root.isObject() || !root.path("sql").isTextual() || root.path("sql").asText().isBlank()) {
            throw new ModelClientException("模型 JSON 必须包含非空 sql 字符串");
        }
        String answer = root.path("answer").isTextual()
                ? root.path("answer").asText() : "已根据问题生成只读 SQL，请执行后查看结果。";
        return new ModelOutput(root.path("sql").asText(), answer);
    }

    /** Extracts and concatenates only text blocks from an Anthropic Messages response. */
    public String extractAnthropicContent(String responseBody) {
        JsonNode root = readTree(responseBody, "模型响应不是有效 JSON");
        JsonNode content = root.path("content");
        if (!content.isArray() || content.isEmpty()) {
            throw new ModelClientException("模型响应缺少 content 内容");
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode block : content) {
            if (block.path("text").isTextual()
                    && (!block.has("type") || "text".equals(block.path("type").asText()))) {
                if (!text.isEmpty()) {
                    text.append('\n');
                }
                text.append(block.path("text").asText());
            }
        }
        if (text.isEmpty()) {
            throw new ModelClientException("模型响应缺少 content text blocks");
        }
        return text.toString();
    }

    public static String stripCodeFence(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text.trim();
        if (cleaned.startsWith("```")) {
            int firstNewLine = cleaned.indexOf('\n');
            if (firstNewLine >= 0) {
                cleaned = cleaned.substring(firstNewLine + 1);
            }
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.substring(0, cleaned.length() - 3);
            }
        }
        return cleaned.trim();
    }

    private JsonNode readTree(String json, String message) {
        try {
            return objectMapper.readTree(json == null ? "" : json);
        }
        catch (JsonProcessingException exception) {
            throw new ModelClientException(message, exception);
        }
    }

}
