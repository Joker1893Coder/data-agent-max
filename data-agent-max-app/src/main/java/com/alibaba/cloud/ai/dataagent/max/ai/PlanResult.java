/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.List;

/** The SQL and explanatory metadata produced by local or remote planning. */
public record PlanResult(
        String sql,
        String answer,
        double confidence,
        String provider,
        String modelName,
        String mode,
        List<PlanStep> steps) {

    public PlanResult {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

}
