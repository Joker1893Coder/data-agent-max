/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultAiPlannerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private Optional<ModelConnection> selection;
    private final ModelService modelService = new ModelService(null, null, null) {
        @Override
        public Optional<ModelConnection> resolveForPlanning(Long modelId) {
            return selection;
        }
    };
    private final PromptBuilder promptBuilder = new PromptBuilder(null) {
        @Override
        public String buildSystemPrompt() {
            return "system";
        }

        @Override
        public String buildSystemPrompt(String question) {
            return "system";
        }

        @Override
        public String buildUserPrompt(String question) {
            return "user";
        }

        @Override
        public String buildCorrectionPrompt(String question, String previousContent, String validationError) {
            return "correction";
        }
    };
    private final ModelConnection connection = new ModelConnection(7L, "test", "deepseek", "deepseek-chat",
            "https://models.invalid/v1", "secret", true, true, 0.1, 30, ModelProtocol.OPENAI, 512);

    @BeforeEach
    void setUp() {
        selection = Optional.empty();
    }

    @Test
    void retriesExactlyOnceAfterInvalidModelJson() {
        AtomicInteger calls = new AtomicInteger();
        List<String> prompts = new ArrayList<>();
        ModelClient client = (ignored, system, user) -> {
            prompts.add(user);
            return calls.getAndIncrement() == 0 ? "not-json"
                    : "```json\n{\"sql\":\"SELECT 1 AS ok\",\"answer\":\"修正完成\"}\n```";
        };
        selection = Optional.of(connection);
        DefaultAiPlanner planner = planner(client);

        PlanResult result = planner.plan("测试", 7L);
        assertEquals("SELECT 1 AS ok LIMIT 1000", result.sql());
        assertEquals("remote", result.mode());
        assertEquals("deepseek", result.provider());
        assertEquals("deepseek-chat", result.modelName());
        assertEquals(2, calls.get());
        assertEquals(List.of("user", "correction"), prompts);
        assertTrue(result.steps().stream().anyMatch(step -> step.detail().contains("一次纠错")));
    }

    @Test
    void fallsBackToLocalAfterRemoteFailureWithoutPretendingRemoteSuccess() {
        ModelClient client = (ignored, system, user) -> {
            throw new ModelClientException("模型服务暂时不可用");
        };
        selection = Optional.of(connection);
        DefaultAiPlanner planner = planner(client);

        PlanResult result = planner.plan("销售总额");
        assertEquals("local", result.mode());
        assertEquals(LocalPlanner.PROVIDER, result.provider());
        assertTrue(result.answer().contains("回退"));
        assertTrue(result.steps().stream().anyMatch(step -> "FAILED".equals(step.status())));
        assertTrue(result.sql().contains("SUM(net_amount)"));
    }

    @Test
    void usesLocalPlannerWhenNoModelHasCredentials() {
        selection = Optional.empty();
        ModelClient client = (ignored, system, user) -> {
            throw new AssertionError("无密钥时不得发起远端请求");
        };
        PlanResult result = planner(client).plan("订单量");
        assertEquals("local", result.mode());
        assertTrue(result.sql().contains("COUNT(*)"));
    }

    @Test
    void configuredLocalModelNeverUsesRemoteFallback() {
        selection = Optional.of(new ModelConnection(1L, "local", "local", "max-local-analyst", "local://in-process",
                null, true, true, 0.1, 45, ModelProtocol.OPENAI, 4096));
        ModelClient client = (ignored, system, user) -> {
            throw new AssertionError("本地模型不得发起远端请求");
        };
        PlanResult result = planner(client).plan("按月分析销售额和订单量");
        assertEquals("local", result.mode());
        assertTrue(result.confidence() > 0.9);
        assertTrue(!result.answer().contains("回退"));
    }

    private DefaultAiPlanner planner(ModelClient client) {
        return new DefaultAiPlanner(new LocalPlanner(), modelService, client, promptBuilder,
                new SqlExtractor(objectMapper), new SqlGuard());
    }

}
