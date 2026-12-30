/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.permission;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/permissions")
public class PermissionController {

    private final PermissionService permissions;

    public PermissionController(PermissionService permissions) {
        this.permissions = permissions;
    }

    @GetMapping("/mine")
    public ApiResponse<PermissionService.Mine> mine() {
        return ApiResponse.ok(permissions.mine(AuthContext.current()));
    }

    @GetMapping("/catalog")
    public ApiResponse<PermissionService.Matrix> catalog() {
        return ApiResponse.ok(permissions.catalog(AuthContext.current()));
    }

    @GetMapping("/matrix")
    public ApiResponse<PermissionService.Matrix> matrix(@RequestParam(defaultValue = "ADMIN") String role) {
        return ApiResponse.ok(permissions.matrix(AuthContext.current(), role));
    }

    @PutMapping("/{role}/{resource}/{action}")
    public ApiResponse<PermissionService.Policy> update(@PathVariable String role, @PathVariable String resource,
            @PathVariable String action, @Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok(permissions.update(AuthContext.current(), role, resource, action, request.allowed()));
    }

    @PostMapping("/reset")
    public ApiResponse<PermissionService.Matrix> reset(@Valid @RequestBody ResetRequest request) {
        return ApiResponse.ok(permissions.reset(AuthContext.current(), request.role()));
    }

    public record UpdateRequest(@NotNull Boolean allowed) {
    }

    public record ResetRequest(@NotBlank String role) {
    }

}
