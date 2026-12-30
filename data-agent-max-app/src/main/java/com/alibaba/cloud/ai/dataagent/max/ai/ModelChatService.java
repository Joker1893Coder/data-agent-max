/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import org.springframework.stereotype.Service;

/** General plain-text model chat for non-SQL agents such as Hive metadata interpretation. */
@Service
public class ModelChatService {

    private final ModelService modelService;
    private final ModelClient modelClient;

    public ModelChatService(ModelService modelService, ModelClient modelClient) {
        this.modelService = modelService;
        this.modelClient = modelClient;
    }

    public String chat(String systemPrompt, String userPrompt) {
        return chat(systemPrompt, userPrompt, null);
    }

    public String chat(String systemPrompt, String userPrompt, Long modelId) {
        ModelConnection connection = modelService.resolveForPlanning(modelId)
                .orElseThrow(() -> new ModelClientException("未配置可用的远程模型，请使用本地确定性回退"));
        if (ModelProvider.from(connection.provider()) == ModelProvider.LOCAL) {
            throw new ModelClientException("本地 SQL 规划器不支持通用文本生成，请使用本地确定性回退");
        }
        String response = modelClient.chat(connection, systemPrompt == null ? "" : systemPrompt,
                userPrompt == null ? "" : userPrompt);
        if (response == null || response.isBlank()) {
            throw new ModelClientException("模型返回了空响应");
        }
        return response.trim();
    }

}
