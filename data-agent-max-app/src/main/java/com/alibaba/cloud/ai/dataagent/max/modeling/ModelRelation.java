/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.time.LocalDateTime;

public record ModelRelation(long id, long projectId, long sourceEntityId, long targetEntityId,
        String relationType, String cardinality, String joinKeys, String description, LocalDateTime createdAt) {
}
