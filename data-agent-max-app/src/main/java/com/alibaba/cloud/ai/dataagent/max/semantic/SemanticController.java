/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.semantic;

import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController("v4SemanticController")
@RequestMapping("/api/semantic")
public class SemanticController {

    private final SemanticService semantic;

    public SemanticController(SemanticService semantic) {
        this.semantic = semantic;
    }

    @GetMapping("/views")
    public ApiResponse<PageResponse<SemanticService.SemanticView>> list(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String domainCode) {
        return ApiResponse.ok(semantic.list(page, size, domainCode));
    }

    @PostMapping("/views")
    public ApiResponse<SemanticService.SemanticView> create(@RequestBody SemanticService.ViewRequest request) {
        return ApiResponse.ok(semantic.create(request));
    }

    @PutMapping("/views/{id}")
    public ApiResponse<SemanticService.SemanticView> update(@PathVariable long id,
            @RequestBody SemanticService.ViewRequest request) {
        return ApiResponse.ok(semantic.update(id, request));
    }

    @DeleteMapping("/views/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        semantic.delete(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/compile")
    public ApiResponse<SemanticService.Compilation> compile(@RequestBody SemanticService.CompileRequest request) {
        return ApiResponse.ok(semantic.compile(request));
    }

    @PostMapping("/query")
    public ApiResponse<SemanticService.QueryResponse> query(@RequestBody SemanticService.CompileRequest request) {
        return ApiResponse.ok(semantic.query(request));
    }
}
