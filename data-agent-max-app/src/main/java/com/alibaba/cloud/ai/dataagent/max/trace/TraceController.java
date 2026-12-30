/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.trace;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/traces")
public class TraceController {

    private final TraceService traces;

    public TraceController(TraceService traces) {
        this.traces = traces;
    }

    @GetMapping
    public ApiResponse<PageResponse<TraceService.TraceListItem>> list(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(traces.list(page, size));
    }

    @GetMapping("/{taskId}")
    public ApiResponse<TraceService.TraceDetail> detail(@PathVariable String taskId) {
        return ApiResponse.ok(traces.get(taskId));
    }

}
