/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.time.LocalDateTime;
import java.util.List;

public record ModelEntity(long id, long projectId, String name, String entityType, String grain,
        List<ModelField> fields, String description, String classification, String sourceMapping,
        LocalDateTime createdAt, LocalDateTime updatedAt) {

    public ModelEntity {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }
}
