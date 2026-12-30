package com.alibaba.cloud.ai.dataagent.max.auth;

/**
 * Authenticated user information safe to expose to controllers and API responses.
 */
public record CurrentUser(Long id, String username, String displayName, String role, String regionScope) {

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

}
