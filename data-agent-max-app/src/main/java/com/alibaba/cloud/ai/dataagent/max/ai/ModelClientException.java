/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

/** Safe, user-facing model transport or response-format failure. */
public class ModelClientException extends RuntimeException {

    public ModelClientException(String message) {
        super(message);
    }

    public ModelClientException(String message, Throwable cause) {
        super(message, cause);
    }

}
