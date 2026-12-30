/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.common.pagination;

import java.util.List;

/** A page whose total always describes the complete filtered result set. */
public record PageResponse<T>(List<T> items, int page, int size, long total, long totalPages) {

    public PageResponse {
        items = List.copyOf(items);
        if (total < 0) {
            throw new IllegalArgumentException("total must not be negative");
        }
    }

    public static <T> PageResponse<T> of(List<T> items, PageRequest request, long total) {
        long totalPages = total == 0 ? 0 : (total - 1) / request.size() + 1;
        return new PageResponse<>(items, request.page(), request.size(), total, totalPages);
    }
}
