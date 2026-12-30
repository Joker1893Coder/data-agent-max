/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Internal resolved connection. Its string form never contains the secret. */
public record ModelConnection(
        Long id,
        String name,
        String provider,
        String model,
        String baseUrl,
        @JsonIgnore String apiKey,
        boolean enabled,
        boolean isDefault,
        double temperature,
        int timeoutSeconds,
        ModelProtocol protocol,
        int maxTokens) {

    public boolean configured() {
        return ModelProvider.from(provider) == ModelProvider.LOCAL || (apiKey != null && !apiKey.isBlank());
    }

    @Override
    public String toString() {
        return "ModelConnection[id=" + id + ", name=" + name + ", provider=" + provider
                + ", model=" + model + ", baseUrl=" + baseUrl + ", apiKeyConfigured="
                + configured() + ", enabled=" + enabled + ", isDefault=" + isDefault
                + ", protocol=" + protocol + ", maxTokens=" + maxTokens + "]";
    }

}
