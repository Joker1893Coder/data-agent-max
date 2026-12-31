/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.time.LocalDateTime;

public record ModelProject(long id, String code, String name, String methodology, String description,
        Long sourceDatasourceId, String sourceSchema, long ownerId, String status,
        LocalDateTime createdAt, LocalDateTime updatedAt) {
}
