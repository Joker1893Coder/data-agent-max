/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Safe model DTO. It deliberately has no API-key or encrypted-secret property. */
public record ModelView(
        Long id,
        String name,
        String provider,
        String model,
        String baseUrl,
        boolean enabled,
        @JsonProperty("isDefault") boolean isDefault,
        boolean configured,
        double temperature,
        int timeoutSeconds,
        String protocol,
        int maxTokens) {

    @JsonProperty("default")
    public boolean defaultValue() {
        return isDefault;
    }

}
