/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

/** Strict JSON payload requested from an OpenAI-compatible model. */
public record ModelOutput(String sql, String answer) {
}
