/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.common.pagination;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;

/** Validated, one-based pagination parameters shared by list endpoints. */
public record PageRequest(int page, int size) {

    public static final int DEFAULT_PAGE = 1;

    public static final int DEFAULT_SIZE = 20;

    public static final int MAX_SIZE = 200;

    public PageRequest {
        if (page < 1) {
            throw ApiException.badRequest("页码必须从 1 开始");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw ApiException.badRequest("每页条数必须在 1 到 200 之间");
        }
    }

    public static PageRequest of(Integer page, Integer size) {
        return new PageRequest(page == null ? DEFAULT_PAGE : page, size == null ? DEFAULT_SIZE : size);
    }

    public static PageRequest of(int page, int size) {
        return new PageRequest(page, size);
    }

    /** Pagination is opt-in so existing clients continue to receive legacy arrays. */
    public static boolean requested(Integer page, Integer size) {
        return page != null || size != null;
    }

    public long offset() {
        return (long) (page - 1) * size;
    }
}
