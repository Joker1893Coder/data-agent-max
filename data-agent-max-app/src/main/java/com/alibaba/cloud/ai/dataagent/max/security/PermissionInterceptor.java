/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.security;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthException;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.permission.PermissionCatalog;
import com.alibaba.cloud.ai.dataagent.max.permission.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/** Enforces catalog policies before any mapped API controller method executes. */
@Component
public class PermissionInterceptor implements HandlerInterceptor {

    private final PermissionService permissions;

    public PermissionInterceptor(PermissionService permissions) {
        this.permissions = permissions;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.startsWith("/api/auth/") || "/api/system/health".equals(path)) {
            return true;
        }
        CurrentUser user = AuthContext.current();
        if ("/api/permissions/mine".equals(path)) {
            AuthContext.markDynamicPermissionChecked();
            return true;
        }
        if (path.startsWith("/api/permissions/")) {
            // A custom permissions:manage grant must never elevate a non-admin.
            permissions.requireAdministrator(user);
            AuthContext.markDynamicPermissionChecked();
            return true;
        }
        PermissionCatalog.EndpointPermission endpoint = PermissionCatalog.endpoint(request.getMethod(), path)
                .orElseThrow(AuthException::forbidden);
        permissions.require(user, endpoint.resource(), endpoint.action());
        AuthContext.markDynamicPermissionChecked();
        return true;
    }

}
