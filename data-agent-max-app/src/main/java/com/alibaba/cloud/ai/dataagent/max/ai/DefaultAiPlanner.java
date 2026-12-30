/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/** Chooses the configured remote model when available, otherwise uses deterministic local planning. */
@Primary
@Service
public class DefaultAiPlanner implements AiPlanner {

    private final LocalPlanner localPlanner;
    private final ModelService modelService;
    private final ModelClient modelClient;
    private final PromptBuilder promptBuilder;
    private final SqlExtractor sqlExtractor;
    private final SqlGuard sqlGuard;

    public DefaultAiPlanner(LocalPlanner localPlanner, ModelService modelService, ModelClient modelClient,
            PromptBuilder promptBuilder, SqlExtractor sqlExtractor, SqlGuard sqlGuard) {
        this.localPlanner = localPlanner;
        this.modelService = modelService;
        this.modelClient = modelClient;
        this.promptBuilder = promptBuilder;
        this.sqlExtractor = sqlExtractor;
        this.sqlGuard = sqlGuard;
    }

    @Override
    public PlanResult plan(String question, Long modelId) {
        Optional<PlanResult> safety = localPlanner.safetyPlan(question);
        if (safety.isPresent()) {
            return safety.get();
        }
        Optional<ModelConnection> selection = modelService.resolveForPlanning(modelId);
        if (selection.isEmpty()) {
            PlanResult local = localPlanner.plan(question);
            if (modelId == null) {
                return local;
            }
            return new PlanResult(local.sql(), "所选模型未配置密钥，已回退本地规划。" + local.answer(),
                    local.confidence(), local.provider(), local.modelName(), local.mode(), local.steps());
        }
        ModelConnection connection = selection.get();
        if (ModelProvider.LOCAL.id().equals(connection.provider())) {
            return localPlanner.plan(question);
        }
        long started = System.nanoTime();
        try {
            return planRemote(question, connection, started);
        }
        catch (ModelClientException exception) {
            PlanResult local = localPlanner.plan(question);
            List<PlanStep> steps = new ArrayList<>();
            steps.add(new PlanStep("remote-model", "FAILED", elapsedMillis(started), safeMessage(exception)));
            steps.addAll(local.steps());
            return new PlanResult(local.sql(), "远端模型暂不可用，已安全回退本地规划。" + local.answer(),
                    Math.min(local.confidence(), 0.68), local.provider(), local.modelName(), "local", steps);
        }
    }

    private PlanResult planRemote(String question, ModelConnection connection, long started) {
        String systemPrompt = promptBuilder.buildSystemPrompt(question);
        String content = modelClient.chat(connection, systemPrompt, promptBuilder.buildUserPrompt(question));
        try {
            return toResult(content, connection, started, false);
        }
        catch (ModelClientException | IllegalArgumentException exception) {
            String correction = promptBuilder.buildCorrectionPrompt(question, content, safeMessage(exception));
            String corrected = modelClient.chat(connection, systemPrompt, correction);
            try {
                return toResult(corrected, connection, started, true);
            }
            catch (ModelClientException | IllegalArgumentException second) {
                throw new ModelClientException("模型纠错后仍未返回安全 SQL JSON，请调整问题或切换模型", second);
            }
        }
    }

    private PlanResult toResult(String content, ModelConnection connection, long started, boolean corrected) {
        ModelOutput output = sqlExtractor.extractPlan(content);
        String sql = sqlGuard.validate(output.sql());
        String answer = output.answer() == null || output.answer().isBlank()
                ? "已根据问题生成只读 SQL，请执行后查看结果。" : output.answer().trim();
        List<PlanStep> steps = List.of(
                new PlanStep("semantic-context", "COMPLETED", 0, "加载白名单 schema、指标和已验证示例"),
                new PlanStep("remote-model", "COMPLETED", elapsedMillis(started),
                        corrected ? "模型生成并通过一次纠错重试"
                                : connection.protocol() + " 协议模型生成"),
                new PlanStep("sql-validation", "COMPLETED", 0, "只读校验通过，行数上限 1000"));
        return new PlanResult(sql, answer, corrected ? 0.82 : 0.88,
                connection.provider(), connection.model(), "remote", steps);
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return "模型请求失败";
        }
        return message.length() > 240 ? message.substring(0, 240) : message;
    }

}
