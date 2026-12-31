/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

/** Logical column attributes shared by all modeling methods. */
public record ModelField(String name, String type, Boolean nullable, boolean pk, boolean businessKey,
        boolean hashKey, boolean loadTimestamp, boolean recordSource, String description) {

    public ModelField {
        type = type == null || type.isBlank() ? "STRING" : type.trim();
    }

    public boolean isNullable() {
        return nullable == null || nullable;
    }

    public static ModelField of(String name, String type) {
        return new ModelField(name, type, true, false, false, false, false, false, null);
    }
}
