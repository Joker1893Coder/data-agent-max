/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.permission;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Single source of truth for roles, policy dimensions, defaults and HTTP endpoint
 * authorization. Unknown dimensions and unmapped controller endpoints are denied.
 */
public final class PermissionCatalog {

    public static final String ADMIN = "ADMIN";
    public static final String ANALYST = "ANALYST";
    public static final String VIEWER = "VIEWER";
    public static final String DATA_ENGINEER = "DATA_ENGINEER";
    public static final String DATA_STEWARD = "DATA_STEWARD";

    private static final List<String> ROLES = List.of(ADMIN, ANALYST, VIEWER, DATA_ENGINEER, DATA_STEWARD);

    private static final List<String> RESOURCES = List.of("overview", "chat", "sql", "metrics", "knowledge",
            "dashboards", "reports", "alerts", "datasources", "models", "users", "audit", "system", "hive",
            "governance", "clusters", "agent", "semantic", "fusion", "deliverables", "skills", "traces", "domains",
            "cluster_ops", "assets", "modeling", "orchestration", "ai_scenarios", "permissions");

    private static final List<String> ACTIONS = List.of("view", "execute", "create", "edit", "delete", "test",
            "activate", "evaluate", "download", "manage", "sync", "explain", "feedback", "export");

    private static final List<Endpoint> ENDPOINTS = endpoints();

    private PermissionCatalog() {
    }

    public static List<String> roles() {
        return ROLES;
    }

    public static List<String> resources() {
        return RESOURCES;
    }

    public static List<String> actions() {
        return ACTIONS;
    }

    public static boolean isRole(String role) {
        return ROLES.contains(role);
    }

    public static boolean isResource(String resource) {
        return RESOURCES.contains(resource);
    }

    public static boolean isAction(String action) {
        return ACTIONS.contains(action);
    }

    public static boolean defaultAllowed(String role, String resource, String action) {
        if (!isRole(role) || !isResource(resource) || !isAction(action)) {
            return false;
        }
        if (ADMIN.equals(role)) {
            return true;
        }
        return switch (role) {
            case ANALYST -> analystDefault(resource, action);
            case VIEWER -> viewerDefault(resource, action);
            case DATA_ENGINEER -> engineerDefault(resource, action);
            case DATA_STEWARD -> stewardDefault(resource, action);
            default -> false;
        };
    }

    public static Optional<EndpointPermission> endpoint(String method, String path) {
        if (method == null || path == null) {
            return Optional.empty();
        }
        String normalizedMethod = method.toUpperCase(Locale.ROOT);
        PathContainer container = PathContainer.parsePath(path);
        return ENDPOINTS.stream()
                .filter(endpoint -> endpoint.method().equals(normalizedMethod) && endpoint.pattern().matches(container))
                .findFirst()
                .map(endpoint -> new EndpointPermission(endpoint.resource(), endpoint.action()));
    }

    private static boolean analystDefault(String resource, String action) {
        return switch (resource) {
            case "overview" -> only(action, "view");
            case "chat" -> only(action, "view", "execute", "create", "feedback");
            case "sql" -> only(action, "view", "execute", "create", "edit", "delete", "explain");
            case "metrics" -> only(action, "view", "create", "edit");
            case "knowledge" -> only(action, "view", "create", "edit");
            case "dashboards" -> only(action, "view", "create", "edit", "delete");
            case "reports" -> only(action, "view", "create", "download");
            case "alerts" -> only(action, "view", "create");
            case "models" -> only(action, "view");
            case "audit" -> only(action, "view", "export");
            case "system" -> only(action, "view", "feedback");
            case "hive" -> only(action, "view", "create", "edit", "delete", "explain");
            case "governance" -> only(action, "view", "create", "edit", "evaluate");
            case "agent" -> only(action, "view", "execute", "create");
            case "semantic" -> only(action, "view", "execute", "create", "edit");
            case "fusion" -> only(action, "view", "execute", "create");
            case "deliverables" -> only(action, "view", "execute", "create", "download");
            case "skills" -> only(action, "view", "execute", "create", "edit", "delete", "test");
            case "traces" -> only(action, "view", "export");
            case "domains" -> only(action, "view", "create", "edit");
            case "cluster_ops" -> only(action, "view", "download");
            case "assets" -> only(action, "view", "create", "edit");
            case "modeling", "orchestration", "ai_scenarios" -> only(action, "view", "execute", "create", "edit");
            default -> false;
        };
    }

    private static boolean viewerDefault(String resource, String action) {
        return switch (resource) {
            case "overview", "metrics", "knowledge", "dashboards", "alerts", "models", "system", "hive",
                    "governance" -> only(action, "view");
            // Chat execution is read-only analytics; it does not grant SQL workspace access.
            case "chat" -> only(action, "view", "execute");
            case "sql" -> only(action, "view");
            case "reports" -> only(action, "view", "download");
            case "audit" -> only(action, "view", "export");
            case "agent", "semantic", "fusion" -> only(action, "view", "execute");
            case "deliverables" -> only(action, "view", "execute", "download");
            case "skills", "traces", "domains" -> only(action, "view");
            case "cluster_ops", "assets", "modeling", "orchestration" -> only(action, "view", "download");
            case "ai_scenarios" -> only(action, "view", "execute");
            default -> false;
        };
    }

    private static boolean engineerDefault(String resource, String action) {
        return switch (resource) {
            case "overview", "metrics", "knowledge", "models", "system" -> only(action, "view");
            case "sql" -> only(action, "view", "execute", "create", "edit", "delete", "explain");
            case "hive" -> only(action, "view", "create", "edit", "delete", "sync", "explain");
            case "clusters" -> only(action, "view", "sync");
            case "reports" -> only(action, "view", "download");
            case "audit" -> only(action, "view", "export");
            case "agent" -> only(action, "view", "execute", "create");
            case "semantic" -> only(action, "view", "execute");
            case "fusion" -> only(action, "view", "execute", "create", "edit", "delete");
            case "deliverables" -> only(action, "view", "execute", "download");
            case "skills" -> only(action, "view", "execute", "create", "edit", "test");
            case "traces" -> only(action, "view", "export");
            case "domains" -> only(action, "view");
            case "cluster_ops" -> only(action, "view", "execute", "create", "edit", "manage", "sync", "test", "download",
                    "evaluate");
            case "assets", "modeling" -> only(action, "view", "execute", "create", "edit", "delete", "download",
                    "evaluate");
            case "orchestration" -> only(action, "view", "execute", "create", "edit", "delete", "manage", "sync",
                    "test", "activate");
            case "ai_scenarios" -> only(action, "view", "execute", "evaluate");
            default -> false;
        };
    }

    private static boolean stewardDefault(String resource, String action) {
        return switch (resource) {
            case "overview", "models", "system" -> only(action, "view");
            case "metrics", "knowledge" -> only(action, "view", "create", "edit");
            case "hive" -> only(action, "view", "edit", "explain");
            case "clusters" -> only(action, "view");
            case "governance" -> only(action, "view", "create", "edit", "delete", "evaluate", "manage");
            case "agent", "deliverables", "skills", "traces" -> only(action, "view");
            case "semantic" -> only(action, "view", "create", "edit");
            case "fusion" -> only(action, "view");
            case "domains" -> only(action, "view", "create", "edit", "delete");
            case "cluster_ops", "orchestration" -> only(action, "view", "download");
            case "assets" -> only(action, "view", "create", "edit", "evaluate", "manage", "download");
            case "modeling" -> only(action, "view", "create", "edit", "execute", "download");
            case "ai_scenarios" -> only(action, "view", "execute");
            default -> false;
        };
    }

    private static boolean only(String action, String... allowed) {
        for (String candidate : allowed) {
            if (candidate.equals(action)) {
                return true;
            }
        }
        return false;
    }

    private static List<Endpoint> endpoints() {
        PathPatternParser parser = new PathPatternParser();
        return List.of(
                new Endpoint(HttpMethod.GET, "/api/dashboard/summary", "overview", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/system/demo-stats", "system", "view", parser),

                new Endpoint(HttpMethod.GET, "/api/chat/sessions", "chat", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/chat/sessions", "chat", "create", parser),
                new Endpoint(HttpMethod.GET, "/api/chat/sessions/{id}/messages", "chat", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/chat/ask", "chat", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/chat/messages/{id}/feedback", "chat", "feedback", parser),

                new Endpoint(HttpMethod.POST, "/api/sql/execute", "sql", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/sql/explain", "sql", "explain", parser),
                new Endpoint(HttpMethod.GET, "/api/sql/snippets", "sql", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/sql/snippets", "sql", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/sql/snippets/{id}", "sql", "delete", parser),

                new Endpoint(HttpMethod.GET, "/api/metrics", "metrics", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/metrics", "metrics", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/metrics/{id}", "metrics", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/metrics/{id}", "metrics", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/knowledge", "knowledge", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/knowledge", "knowledge", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/knowledge/{id}", "knowledge", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/lineage", "metrics", "view", parser),

                new Endpoint(HttpMethod.GET, "/api/dashboards", "dashboards", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/dashboards", "dashboards", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/dashboards/{id}", "dashboards", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/reports", "reports", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/reports", "reports", "create", parser),
                new Endpoint(HttpMethod.GET, "/api/reports/{id}/download", "reports", "download", parser),
                new Endpoint(HttpMethod.GET, "/api/alerts", "alerts", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/alerts/rules", "alerts", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/alerts/evaluate", "alerts", "evaluate", parser),

                new Endpoint(HttpMethod.GET, "/api/datasources", "datasources", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/datasources", "datasources", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/datasources/{id}/test", "datasources", "test", parser),
                new Endpoint(HttpMethod.DELETE, "/api/datasources/{id}", "datasources", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/models", "models", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/models", "models", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/models/{id}", "models", "edit", parser),
                new Endpoint(HttpMethod.POST, "/api/models/{id}/activate", "models", "activate", parser),
                new Endpoint(HttpMethod.POST, "/api/models/{id}/test", "models", "test", parser),
                new Endpoint(HttpMethod.DELETE, "/api/models/{id}", "models", "delete", parser),

                new Endpoint(HttpMethod.GET, "/api/users", "users", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/users", "users", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/users/{id}", "users", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/users/{id}", "users", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/audit", "audit", "manage", parser),
                new Endpoint(HttpMethod.GET, "/api/audit/{traceId}", "audit", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/export/query/{traceId}.csv", "audit", "export", parser),
                new Endpoint(HttpMethod.POST, "/api/feedback", "system", "feedback", parser),

                new Endpoint(HttpMethod.GET, "/api/clusters", "clusters", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/clusters", "clusters", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/clusters/{id}", "clusters", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/clusters/{id}", "clusters", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/clusters/{id}/nodes", "clusters", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/clusters/{id}/services", "clusters", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/clusters/{id}/operations", "clusters", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/clusters/{id}/test", "clusters", "test", parser),
                new Endpoint(HttpMethod.POST, "/api/clusters/{id}/sync", "clusters", "sync", parser),
                new Endpoint(HttpMethod.POST, "/api/clusters/{id}/start", "clusters", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/clusters/{id}/stop", "clusters", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/clusters/{id}/restart", "clusters", "manage", parser),

                new Endpoint(HttpMethod.GET, "/api/hive/**", "hive", "view", parser),
                new Endpoint(HttpMethod.PUT, "/api/hive/tables/{id}/description", "hive", "edit", parser),
                new Endpoint(HttpMethod.PUT, "/api/hive/tables/{id}/columns/{columnName}", "hive", "edit", parser),
                new Endpoint(HttpMethod.POST, "/api/hive/datasources/{id}/sync", "hive", "sync", parser),
                new Endpoint(HttpMethod.POST, "/api/hive/tables/{id}/interpret", "hive", "explain", parser),
                new Endpoint(HttpMethod.POST, "/api/hive/column-lineage", "hive", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/hive/column-lineage/{id}", "hive", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/hive/column-lineage/{id}", "hive", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/hive/lineage", "hive", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/hive/lineage/{id}", "hive", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/hive/lineage/{id}", "hive", "delete", parser),

                new Endpoint(HttpMethod.GET, "/api/agent/tasks", "agent", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/agent/tasks", "agent", "create", parser),
                new Endpoint(HttpMethod.GET, "/api/agent/tasks/{id}", "agent", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/agent/tasks/{id}/execute", "agent", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/agent/tasks/{id}/retry", "agent", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/agent/tasks/{id}/replay", "agent", "execute", parser),
                new Endpoint(HttpMethod.GET, "/api/agent/tasks/{id}/trace", "traces", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/traces", "traces", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/traces/{taskId}", "traces", "view", parser),

                new Endpoint(HttpMethod.GET, "/api/semantic/views", "semantic", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/semantic/views", "semantic", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/semantic/views/{id}", "semantic", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/semantic/views/{id}", "semantic", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/semantic/compile", "semantic", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/semantic/query", "semantic", "execute", parser),

                new Endpoint(HttpMethod.GET, "/api/fusion/overview", "fusion", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/fusion/datasets", "fusion", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/fusion/datasets", "fusion", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/fusion/datasets/{id}", "fusion", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/fusion/query", "fusion", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/fusion/rag", "fusion", "execute", parser),
                new Endpoint(HttpMethod.GET, "/api/fusion/rag/sessions/{id}", "fusion", "view", parser),

                new Endpoint(HttpMethod.GET, "/api/deliverables", "deliverables", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/deliverables", "deliverables", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/deliverables/forecast", "deliverables", "execute", parser),
                new Endpoint(HttpMethod.GET, "/api/deliverables/{id}/download", "deliverables", "download", parser),

                new Endpoint(HttpMethod.GET, "/api/skills", "skills", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/skills", "skills", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/skills/{id}", "skills", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/skills/{id}", "skills", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/{id}/run", "skills", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/{id}/publish", "skills", "edit", parser),
                new Endpoint(HttpMethod.GET, "/api/skills/{id}/runs", "skills", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/runs/{runId}/rerun", "skills", "execute", parser),
                new Endpoint(HttpMethod.GET, "/api/skills/approvals", "skills", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/approvals/{id}/approve", "skills", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/approvals/{id}/reject", "skills", "manage", parser),
                new Endpoint(HttpMethod.GET, "/api/skills/notifications", "skills", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/notifications", "skills", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/skills/notifications/{id}/test", "skills", "test", parser),

                new Endpoint(HttpMethod.GET, "/api/domains", "domains", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/domains", "domains", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/domains/{code}", "domains", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/domains/{code}", "domains", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/domains/{code}/documents", "domains", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/domains/{code}/documents", "domains", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/domains/documents/{id}", "domains", "delete", parser),
                new Endpoint(HttpMethod.GET, "/api/domains/{code}/members", "domains", "view", parser),
                new Endpoint(HttpMethod.PUT, "/api/domains/{code}/members/{userId}", "domains", "manage", parser),
                new Endpoint(HttpMethod.DELETE, "/api/domains/{code}/members/{userId}", "domains", "manage", parser),

                new Endpoint(HttpMethod.GET, "/api/cluster-ops/inspections/{id}/download", "cluster_ops", "download", parser),
                new Endpoint(HttpMethod.GET, "/api/cluster-ops/**", "cluster_ops", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/cluster-ops/clusters/{id}/collect", "cluster_ops", "sync", parser),
                new Endpoint(HttpMethod.POST, "/api/cluster-ops/clusters/{id}/metrics", "cluster_ops", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/cluster-ops/clusters/{id}/diagnose", "cluster_ops", "evaluate", parser),
                new Endpoint(HttpMethod.POST, "/api/cluster-ops/clusters/{id}/inspections", "cluster_ops", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/cluster-ops/clusters/{id}/schedule", "cluster_ops", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/cluster-ops/recommendations/{id}/acknowledge", "cluster_ops", "edit", parser),
                new Endpoint(HttpMethod.POST, "/api/cluster-ops/sources", "cluster_ops", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/cluster-ops/sources/{id}", "cluster_ops", "delete", parser),

                new Endpoint(HttpMethod.GET, "/api/assets/**", "assets", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/assets/sync", "assets", "sync", parser),
                new Endpoint(HttpMethod.PUT, "/api/assets/{assetType}/{id}", "assets", "edit", parser),
                new Endpoint(HttpMethod.POST, "/api/assets/issues", "assets", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/assets/issues/{id}", "assets", "edit", parser),
                new Endpoint(HttpMethod.POST, "/api/assets/issues/{id}/events", "assets", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/assets/{assetType}/{id}/reviews", "assets", "create", parser),
                new Endpoint(HttpMethod.POST, "/api/assets/{assetType}/{id}/subscribe", "assets", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/assets/{assetType}/{id}/subscribe", "assets", "edit", parser),

                new Endpoint(HttpMethod.GET, "/api/modeling/generations/{id}/download", "modeling", "download", parser),
                new Endpoint(HttpMethod.GET, "/api/modeling/**", "modeling", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/modeling/projects", "modeling", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/modeling/projects/{id}", "modeling", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/modeling/projects/{id}", "modeling", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/modeling/projects/{id}/entities", "modeling", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/modeling/entities/{id}", "modeling", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/modeling/entities/{id}", "modeling", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/modeling/projects/{id}/relations", "modeling", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/modeling/relations/{id}", "modeling", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/modeling/projects/{id}/validate", "modeling", "evaluate", parser),
                new Endpoint(HttpMethod.POST, "/api/modeling/projects/{id}/auto-design", "modeling", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/modeling/projects/{id}/generate", "modeling", "execute", parser),
                new Endpoint(HttpMethod.GET, "/api/orchestration/**", "orchestration", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/connections", "orchestration", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/orchestration/connections/{id}", "orchestration", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/orchestration/connections/{id}", "orchestration", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/connections/{id}/test", "orchestration", "test", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/connections/{id}/sync", "orchestration", "sync", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows", "orchestration", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/orchestration/workflows/{id}", "orchestration", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/orchestration/workflows/{id}", "orchestration", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/tasks", "orchestration", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/orchestration/tasks/{id}", "orchestration", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/orchestration/tasks/{id}", "orchestration", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/dependencies", "orchestration", "create", parser),
                new Endpoint(HttpMethod.DELETE, "/api/orchestration/dependencies/{id}", "orchestration", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/publish", "orchestration", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/enable", "orchestration", "activate", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/disable", "orchestration", "activate", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/retry", "orchestration", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/offline", "orchestration", "manage", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/tasks/{id}/retry-downstream", "orchestration", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/orchestration/workflows/{id}/plan", "orchestration", "execute", parser),

                new Endpoint(HttpMethod.GET, "/api/ai-scenarios", "ai_scenarios", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/ai-scenarios/capabilities", "ai_scenarios", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/ai-scenarios/runs", "ai_scenarios", "view", parser),
                new Endpoint(HttpMethod.GET, "/api/ai-scenarios/evaluations", "ai_scenarios", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/ai-scenarios/{code}/run", "ai_scenarios", "execute", parser),
                new Endpoint(HttpMethod.POST, "/api/ai-scenarios/evaluate", "ai_scenarios", "evaluate", parser),

                new Endpoint(HttpMethod.GET, "/api/governance/**", "governance", "view", parser),
                new Endpoint(HttpMethod.POST, "/api/governance/domains", "governance", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/governance/domains/{id}", "governance", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/governance/domains/{id}", "governance", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/governance/glossary", "governance", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/governance/glossary/{id}", "governance", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/governance/glossary/{id}", "governance", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/governance/quality/rules", "governance", "create", parser),
                new Endpoint(HttpMethod.PUT, "/api/governance/quality/rules/{id}", "governance", "edit", parser),
                new Endpoint(HttpMethod.DELETE, "/api/governance/quality/rules/{id}", "governance", "delete", parser),
                new Endpoint(HttpMethod.POST, "/api/governance/quality/evaluate", "governance", "evaluate", parser),

                new Endpoint(HttpMethod.GET, "/api/permissions/catalog", "permissions", "manage", parser),
                new Endpoint(HttpMethod.GET, "/api/permissions/matrix", "permissions", "manage", parser),
                new Endpoint(HttpMethod.PUT, "/api/permissions/{role}/{resource}/{action}", "permissions", "manage",
                        parser),
                new Endpoint(HttpMethod.POST, "/api/permissions/reset", "permissions", "manage", parser));
    }

    public record EndpointPermission(String resource, String action) {
    }

    private record Endpoint(String method, PathPattern pattern, String resource, String action) {
        private Endpoint(HttpMethod method, String path, String resource, String action, PathPatternParser parser) {
            this(method.name(), parser.parse(path), resource, action);
        }
    }

}
