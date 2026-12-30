/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.Locale;

/** Wire protocol used by a configured model; provider and protocol are deliberately independent. */
public enum ModelProtocol {

    OPENAI,
    ANTHROPIC;

    public static ModelProtocol from(String value) {
        if (value == null || value.isBlank()) {
            return OPENAI;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "OPENAI", "OPENAI_COMPATIBLE", "CHAT_COMPLETIONS" -> OPENAI;
            case "ANTHROPIC", "ANTHROPIC_MESSAGES", "MESSAGES" -> ANTHROPIC;
            default -> throw new IllegalArgumentException("protocol 仅支持 OPENAI 或 ANTHROPIC");
        };
    }

}
