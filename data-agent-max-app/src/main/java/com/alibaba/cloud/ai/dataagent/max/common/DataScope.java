/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.common;

import java.util.Arrays;
import java.util.stream.Collectors;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;

/** Region values are validated and escaped before being used in internally built SQL. */
public final class DataScope {

    private DataScope() {
    }

    public static String regionPredicate(CurrentUser user, String alias) {
        String scope = user.regionScope();
        if (scope == null || scope.isBlank() || "*".equals(scope)) {
            return "1=1";
        }
        String values = Arrays.stream(scope.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .peek(DataScope::validateRegion).map(s -> "'" + s.replace("'", "''") + "'")
                .collect(Collectors.joining(","));
        if (values.isEmpty()) {
            throw ApiException.forbidden("当前账号没有可访问的数据区域");
        }
        return alias + ".region IN (" + values + ")";
    }

    private static void validateRegion(String region) {
        if (!region.matches("[\\p{IsHan}A-Za-z0-9_-]{1,30}")) {
            throw ApiException.forbidden("账号区域权限配置无效");
        }
    }
}
