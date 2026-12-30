/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

/** Replaceable transport boundary used by planning and connection tests. */
public interface ModelClient {

    String chat(ModelConnection connection, String systemPrompt, String userPrompt);

}
