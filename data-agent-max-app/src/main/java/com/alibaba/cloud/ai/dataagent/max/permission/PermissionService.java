/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.permission;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthException;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Database-backed role/resource/action authorization with no permission cache. */
@Service
public class PermissionService {

    private final PermissionRepository repository;

    PermissionService(PermissionRepository repository) {
        this.repository = repository;
    }

    public boolean allows(CurrentUser user, String resource, String action) {
        if (user == null) {
            throw AuthException.unauthorized();
        }
        if (!PermissionCatalog.isRole(user.role()) || !PermissionCatalog.isResource(resource)
                || !PermissionCatalog.isAction(action)) {
            return false;
        }
        // The administrator cannot be locked out, even by direct database edits.
        if (user.isAdmin()) {
            return true;
        }
        return repository.findAllowed(user.role(), resource, action)
                .orElseGet(() -> PermissionCatalog.defaultAllowed(user.role(), resource, action));
    }

    public void require(CurrentUser user, String resource, String action) {
        if (!allows(user, resource, action)) {
            throw AuthException.forbidden();
        }
    }

    /** Permission administration always depends on the immutable ADMIN role. */
    public void requireAdministrator(CurrentUser user) {
        if (user == null) {
            throw AuthException.unauthorized();
        }
        if (!user.isAdmin()) {
            throw AuthException.forbidden();
        }
    }

    public Mine mine(CurrentUser user) {
        if (user == null) {
            throw AuthException.unauthorized();
        }
        return new Mine(user.role(), policiesForRole(user.role()), user.isAdmin());
    }

    public Matrix catalog(CurrentUser user) {
        requireAdministrator(user);
        return matrixForRole(PermissionCatalog.ADMIN);
    }

    public Matrix matrix(CurrentUser user, String role) {
        requireAdministrator(user);
        return matrixForRole(normalizeRole(role));
    }

    @Transactional
    public Policy update(CurrentUser actor, String role, String resource, String action, boolean allowed) {
        requireAdministrator(actor);
        String normalizedRole = normalizeRole(role);
        String normalizedResource = normalizeResource(resource);
        String normalizedAction = normalizeAction(action);
        requireMutableRole(normalizedRole);
        repository.upsert(normalizedRole, normalizedResource, normalizedAction, allowed, actor.id());
        repository.audit(actor.id(), "PERMISSION_UPDATE", normalizedRole + "/" + normalizedResource + "/"
                + normalizedAction + " allowed=" + allowed);
        return new Policy(normalizedResource, normalizedAction, allowed);
    }

    @Transactional
    public Matrix reset(CurrentUser actor, String role) {
        requireAdministrator(actor);
        String normalizedRole = normalizeRole(role);
        requireMutableRole(normalizedRole);
        repository.deleteRole(normalizedRole);
        insertDefaults(normalizedRole);
        repository.audit(actor.id(), "PERMISSION_RESET", normalizedRole);
        return matrixForRole(normalizedRole);
    }

    void insertDefaults(String role) {
        for (Policy policy : defaultPolicies(role)) {
            repository.insertMissing(role, policy.resource(), policy.action(), policy.allowed());
        }
    }

    private Matrix matrixForRole(String role) {
        Map<String, List<Policy>> defaults = new LinkedHashMap<>();
        for (String candidate : PermissionCatalog.roles()) {
            defaults.put(candidate, defaultPolicies(candidate));
        }
        return new Matrix(role, PermissionCatalog.ADMIN.equals(role), PermissionCatalog.roles(),
                PermissionCatalog.resources(), PermissionCatalog.actions(), policiesForRole(role), defaults);
    }

    private List<Policy> policiesForRole(String role) {
        String normalizedRole = normalizeRole(role);
        Map<String, Policy> stored = repository.findByRole(normalizedRole).stream()
                .collect(Collectors.toMap(policy -> key(policy.resource(), policy.action()), Function.identity()));
        java.util.ArrayList<Policy> policies = new java.util.ArrayList<>();
        for (String resource : PermissionCatalog.resources()) {
            for (String action : PermissionCatalog.actions()) {
                Policy policy = stored.get(key(resource, action));
                boolean allowed = PermissionCatalog.ADMIN.equals(normalizedRole)
                        || (policy == null ? PermissionCatalog.defaultAllowed(normalizedRole, resource, action)
                                : policy.allowed());
                policies.add(new Policy(resource, action, allowed));
            }
        }
        return List.copyOf(policies);
    }

    private List<Policy> defaultPolicies(String role) {
        java.util.ArrayList<Policy> policies = new java.util.ArrayList<>();
        for (String resource : PermissionCatalog.resources()) {
            for (String action : PermissionCatalog.actions()) {
                policies.add(new Policy(resource, action, PermissionCatalog.defaultAllowed(role, resource, action)));
            }
        }
        return List.copyOf(policies);
    }

    private static String normalizeRole(String role) {
        String normalized = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (!PermissionCatalog.isRole(normalized)) {
            throw AuthException.badRequest("Unknown role");
        }
        return normalized;
    }

    private static String normalizeResource(String resource) {
        String normalized = resource == null ? "" : resource.trim().toLowerCase(Locale.ROOT);
        if (!PermissionCatalog.isResource(normalized)) {
            throw AuthException.badRequest("Unknown permission resource");
        }
        return normalized;
    }

    private static String normalizeAction(String action) {
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (!PermissionCatalog.isAction(normalized)) {
            throw AuthException.badRequest("Unknown permission action");
        }
        return normalized;
    }

    private static void requireMutableRole(String role) {
        if (PermissionCatalog.ADMIN.equals(role)) {
            throw AuthException.badRequest("ADMIN policies are immutable");
        }
    }

    private static String key(String resource, String action) {
        return resource + "\u0000" + action;
    }

    public record Policy(String resource, String action, boolean allowed) {
    }

    public record Mine(String role, List<Policy> policies, boolean isAdmin) {
    }

    public record Matrix(String role, boolean isAdmin, List<String> roles, List<String> resources,
            List<String> actions, List<Policy> policies, Map<String, List<Policy>> defaults) {
    }

}
