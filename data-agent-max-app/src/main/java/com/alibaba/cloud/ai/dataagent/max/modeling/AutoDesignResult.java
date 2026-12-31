/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

public record AutoDesignResult(ModelProjectDetail project, List<String> assumptions, int sourceTableCount) {
    public AutoDesignResult {
        assumptions = List.copyOf(assumptions);
    }
}
