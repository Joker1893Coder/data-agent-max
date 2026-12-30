/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Model endpoints from docs/max/API_CONTRACT.md. */
@RestController
@RequestMapping("/api/models")
public class ModelController {

    private final ModelService modelService;

    public ModelController(ModelService modelService) {
        this.modelService = modelService;
    }

    @GetMapping
    public ApiResponse<List<ModelView>> list() {
        boolean admin = "ADMIN".equals(AuthContext.current().role());
        return ApiResponse.ok(modelService.list(admin));
    }

    @PostMapping
    public ApiResponse<ModelView> create(@RequestBody ModelRequest request) {
        AuthContext.requireAdmin();
        return ApiResponse.ok(modelService.create(request));
    }

    @PutMapping("/{id}")
    public ApiResponse<ModelView> update(@PathVariable long id, @RequestBody ModelRequest request) {
        AuthContext.requireAdmin();
        return ApiResponse.ok(modelService.update(id, request));
    }

    @PostMapping("/{id}/activate")
    public ApiResponse<ModelView> activate(@PathVariable long id) {
        AuthContext.requireAdmin();
        return ApiResponse.ok(modelService.activate(id));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<ModelTestResult> test(@PathVariable long id) {
        AuthContext.requireAdmin();
        return ApiResponse.ok(modelService.test(id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        AuthContext.requireAdmin();
        modelService.delete(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

}
