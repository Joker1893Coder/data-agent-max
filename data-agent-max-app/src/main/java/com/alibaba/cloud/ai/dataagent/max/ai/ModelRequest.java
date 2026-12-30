/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import com.fasterxml.jackson.annotation.JsonAlias;

/** Administrator model create/update request; a null apiKey preserves the stored key on update. */
public record ModelRequest(
        String name,
        String provider,
        String model,
        String baseUrl,
        String apiKey,
        Boolean enabled,
        @JsonAlias("default") Boolean isDefault,
        Double temperature,
        Integer timeoutSeconds,
        String protocol,
        Integer maxTokens) {
}
