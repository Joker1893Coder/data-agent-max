/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

/** A serializable planning step suitable for the chat API. */
public record PlanStep(String name, String status, long durationMs, String detail) {
}
