/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

/** Creates a read-only analytics plan for a natural-language question. */
public interface AiPlanner {

    PlanResult plan(String question, Long modelId);

    default PlanResult plan(String question) {
        return plan(question, null);
    }

}
