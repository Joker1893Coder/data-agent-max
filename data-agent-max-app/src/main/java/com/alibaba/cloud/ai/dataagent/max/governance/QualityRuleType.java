/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.governance;

import java.util.Locale;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;

/** The complete allow-list of executable governance quality templates. */
public enum QualityRuleType {
    NULL_RATIO,
    DUPLICATE_KEY,
    NEGATIVE_AMOUNT,
    FRESHNESS,
    ROW_COUNT;

    public static QualityRuleType from(String value) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest("质量规则类型不能为空");
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("不支持的质量规则类型，只允许内置安全模板");
        }
    }
}
