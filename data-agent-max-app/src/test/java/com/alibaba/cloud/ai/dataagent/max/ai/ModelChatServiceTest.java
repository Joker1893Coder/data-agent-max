/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelChatServiceTest {

    private Optional<ModelConnection> selection = Optional.empty();
    private final ModelService models = new ModelService(null, null, null) {
        @Override
        public Optional<ModelConnection> resolveForPlanning(Long modelId) {
            return selection;
        }
    };

    @Test
    void returnsGeneralTextWithoutSqlJsonExtraction() {
        AtomicReference<Long> selectedId = new AtomicReference<>();
        ModelService selectedModels = new ModelService(null, null, null) {
            @Override
            public Optional<ModelConnection> resolveForPlanning(Long modelId) {
                selectedId.set(modelId);
                return Optional.of(connection("kimi"));
            }
        };
        ModelClient client = (connection, system, user) -> "  这是普通文本摘要，不是 SQL JSON。  ";
        ModelChatService chat = new ModelChatService(selectedModels, client);

        assertEquals("这是普通文本摘要，不是 SQL JSON。", chat.chat("system", "table metadata", 9L));
        assertEquals(9L, selectedId.get());
    }

    @Test
    void noModelOrLocalModelRequiresExplicitDeterministicFallback() {
        ModelChatService missing = new ModelChatService(models, (connection, system, user) -> "unused");
        assertThrows(ModelClientException.class, () -> missing.chat("s", "u"));

        selection = Optional.of(connection("local"));
        ModelChatService local = new ModelChatService(models, (connection, system, user) -> "unused");
        assertThrows(ModelClientException.class, () -> local.chat("s", "u", 1L));
    }

    private static ModelConnection connection(String provider) {
        return new ModelConnection(1L, "fake", provider, "k3-pro", "https://models.invalid",
                "test-only", true, true, 0.1, 30, ModelProtocol.ANTHROPIC, 512);
    }

}
