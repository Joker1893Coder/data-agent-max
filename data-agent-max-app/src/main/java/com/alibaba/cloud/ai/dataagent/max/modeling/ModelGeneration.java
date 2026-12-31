/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.time.LocalDateTime;

public record ModelGeneration(long id, long projectId, String dialect, String status,
        String ddl, String validationJson, long createdBy, LocalDateTime createdAt) {

    public String downloadFilename() {
        return "model-" + projectId + "-generation-" + id + ".sql";
    }
}
