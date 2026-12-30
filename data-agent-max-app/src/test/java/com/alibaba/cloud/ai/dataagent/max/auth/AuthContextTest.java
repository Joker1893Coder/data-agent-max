package com.alibaba.cloud.ai.dataagent.max.auth;

import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthContextTest {

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    @Test
    void unauthenticatedCurrentUserIsRejected() {
        assertThat(AuthContext.find()).isEmpty();
        assertThatThrownBy(AuthContext::current)
                .isInstanceOfSatisfying(AuthException.class,
                        exception -> assertThat(exception.status()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void adminSatisfiesAdministratorAndAnalystRequirements() {
        CurrentUser admin = setUser(1, "ADMIN");

        assertThat(AuthContext.requireAdmin()).isEqualTo(admin);
        assertThat(AuthContext.requireAnalyst()).isEqualTo(admin);
        assertThat(AuthContext.requireRole("ADMIN", "VIEWER")).isEqualTo(admin);
    }

    @Test
    void analystCannotPerformAdministratorOperations() {
        setUser(2, "ANALYST");

        assertThat(AuthContext.requireAnalyst().id()).isEqualTo(2L);
        assertThatThrownBy(AuthContext::requireAdmin)
                .isInstanceOfSatisfying(AuthException.class,
                        exception -> assertThat(exception.status()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void viewerCannotPerformAnalystOperations() {
        setUser(3, "VIEWER");

        assertThatThrownBy(AuthContext::requireAnalyst)
                .isInstanceOfSatisfying(AuthException.class,
                        exception -> assertThat(exception.status()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void ownershipIsExactButOwnerOrAdminAllowsAdministrator() {
        setUser(8, "VIEWER");
        assertThat(AuthContext.owns(8)).isTrue();
        assertThat(AuthContext.owns(9)).isFalse();
        assertThatThrownBy(() -> AuthContext.requireOwnerOrAdmin(9))
                .isInstanceOf(AuthException.class);

        AuthContext.clear();
        setUser(1, "ADMIN");
        assertThat(AuthContext.owns(9)).isFalse();
        assertThat(AuthContext.requireOwnerOrAdmin(9).role()).isEqualTo("ADMIN");
    }

    @Test
    void legacyRoleChecksAreWrappedOnlyAfterDynamicPermissionCheck() {
        setUser(3, "VIEWER");
        AuthContext.markDynamicPermissionChecked();

        assertThat(AuthContext.requireAnalyst().id()).isEqualTo(3L);
        assertThat(AuthContext.requireAdmin().id()).isEqualTo(3L);

        AuthContext.clear();
        setUser(3, "VIEWER");
        assertThatThrownBy(AuthContext::requireAdmin).isInstanceOf(AuthException.class);
    }

    private static CurrentUser setUser(long id, String role) {
        CurrentUser user = new CurrentUser(id, "user" + id, "User " + id, role, "*");
        AuthContext.set(new AuthenticatedSession(user, "csrf", Instant.parse("2026-01-03T00:00:00Z")));
        return user;
    }

}
