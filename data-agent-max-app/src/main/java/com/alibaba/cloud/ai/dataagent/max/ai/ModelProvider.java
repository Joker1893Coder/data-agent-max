/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.List;
import java.util.Locale;

/** Supported OpenAI-compatible providers and their non-secret defaults. */
public enum ModelProvider {

    LOCAL("local", "", "deterministic-local"),
    DEEPSEEK("deepseek", "https://api.deepseek.com/v1", "deepseek-chat"),
    KIMI("kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
    MINIMAX("minimax", "https://api.minimaxi.com/v1", "MiniMax-Text-01"),
    QWEN("qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
    OPENAI("openai", "https://api.openai.com/v1", "gpt-4o-mini"),
    CUSTOM("custom", "", "");

    private final String id;
    private final String defaultBaseUrl;
    private final String defaultModel;

    ModelProvider(String id, String defaultBaseUrl, String defaultModel) {
        this.id = id;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
    }

    public String id() {
        return id;
    }

    public String defaultBaseUrl() {
        return defaultBaseUrl;
    }

    public String defaultModel() {
        return defaultModel;
    }

    public String environmentApiKey() {
        List<String> names = switch (this) {
            case DEEPSEEK -> List.of("DEEPSEEK_API_KEY");
            case KIMI -> List.of("MOONSHOT_API_KEY", "KIMI_API_KEY");
            case MINIMAX -> List.of("MINIMAX_API_KEY");
            case QWEN -> List.of("DASHSCOPE_API_KEY", "QWEN_API_KEY");
            case OPENAI -> List.of("OPENAI_API_KEY");
            case CUSTOM -> List.of("MAX_AI_API_KEY");
            case LOCAL -> List.of();
        };
        for (String name : names) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    public static ModelProvider from(String value) {
        String normalized = value == null ? "custom" : value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "local", "deterministic" -> LOCAL;
            case "deepseek" -> DEEPSEEK;
            case "kimi", "moonshot" -> KIMI;
            case "minimax", "mini-max" -> MINIMAX;
            case "qwen", "dashscope", "tongyi" -> QWEN;
            case "openai" -> OPENAI;
            case "custom", "openai-compatible", "other" -> CUSTOM;
            default -> throw new IllegalArgumentException("不支持的模型提供方: " + normalized);
        };
    }

}
