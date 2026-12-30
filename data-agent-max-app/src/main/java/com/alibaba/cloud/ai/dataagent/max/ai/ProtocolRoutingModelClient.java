/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/** Selects the wire client without coupling providers to a single protocol. */
@Primary
@Component
public class ProtocolRoutingModelClient implements ModelClient {

    private final OpenAiCompatibleClient openAiClient;
    private final AnthropicMessagesClient anthropicClient;

    public ProtocolRoutingModelClient(OpenAiCompatibleClient openAiClient,
            AnthropicMessagesClient anthropicClient) {
        this.openAiClient = openAiClient;
        this.anthropicClient = anthropicClient;
    }

    @Override
    public String chat(ModelConnection connection, String systemPrompt, String userPrompt) {
        ModelProtocol protocol = connection == null ? ModelProtocol.OPENAI : connection.protocol();
        return (protocol == ModelProtocol.ANTHROPIC ? anthropicClient : openAiClient)
                .chat(connection, systemPrompt, userPrompt);
    }

}
