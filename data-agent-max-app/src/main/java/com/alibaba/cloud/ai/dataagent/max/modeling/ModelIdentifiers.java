/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.Locale;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;

/** Shared input limits and strict identifier policy for stored models and generated DDL. */
public final class ModelIdentifiers {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");

    private ModelIdentifiers() {
    }

    public static String identifier(String value, String label) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw ApiException.badRequest(label + "只能包含字母、数字、下划线，且不能以数字开头（最长 128 字符）");
        }
        return value;
    }

    public static String required(String value, String label, int maximum) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest(label + "不能为空");
        }
        return bounded(value.trim(), label, maximum);
    }

    public static String bounded(String value, String label, int maximum) {
        if (value != null && value.length() > maximum) {
            throw ApiException.badRequest(label + "长度不能超过 " + maximum);
        }
        return value;
    }

    public static String enumValue(String value, String label, String... allowed) {
        String normalized = required(value, label, 40).toUpperCase(Locale.ROOT);
        for (String candidate : allowed) {
            if (candidate.equals(normalized)) {
                return normalized;
            }
        }
        throw ApiException.badRequest(label + "不支持: " + value);
    }

    public static boolean isIdentifier(String value) {
        return value != null && IDENTIFIER.matcher(value).matches();
    }
}
