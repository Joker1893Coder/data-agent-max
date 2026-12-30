/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.fusion;

import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/fusion")
public class FusionController {

    private final FusionService fusion;

    public FusionController(FusionService fusion) {
        this.fusion = fusion;
    }

    @GetMapping("/overview")
    public ApiResponse<FusionService.OverviewView> overview() {
        return ApiResponse.ok(fusion.overview());
    }

    @GetMapping("/datasets")
    public ApiResponse<?> datasets(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(fusion.list(PageRequest.of(page, size)));
        }
        return ApiResponse.ok(fusion.list());
    }

    @PostMapping("/datasets")
    public ApiResponse<FusionService.DatasetView> create(@Valid @RequestBody FusionService.DatasetRequest request) {
        return ApiResponse.ok(fusion.create(request));
    }

    @DeleteMapping("/datasets/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        return ApiResponse.ok(fusion.delete(id));
    }

    @PostMapping("/query")
    public ApiResponse<FusionService.QueryView> query(@Valid @RequestBody FusionService.QueryRequest request) {
        return ApiResponse.ok(fusion.query(request));
    }
}
