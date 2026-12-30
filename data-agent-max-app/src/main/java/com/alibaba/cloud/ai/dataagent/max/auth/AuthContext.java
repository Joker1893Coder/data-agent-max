package com.alibaba.cloud.ai.dataagent.max.auth;

import java.util.Arrays;
import java.util.Optional;

/**
 * Request-bound authentication facade for controllers and services.
 */
public final class AuthContext {

    public static final String USER_ATTRIBUTE = AuthContext.class.getName() + ".USER";
    public static final String SESSION_ATTRIBUTE = AuthContext.class.getName() + ".SESSION";
    public static final String TOKEN_ATTRIBUTE = AuthContext.class.getName() + ".TOKEN";
    public static final String BEARER_ATTRIBUTE = AuthContext.class.getName() + ".BEARER";

    private static final ThreadLocal<AuthenticatedSession> CURRENT = new ThreadLocal<>();

    private static final ThreadLocal<Boolean> DYNAMIC_PERMISSION_CHECKED = ThreadLocal.withInitial(() -> false);

    private AuthContext() {
    }

    public static Optional<CurrentUser> find() {
        return Optional.ofNullable(CURRENT.get()).map(AuthenticatedSession::user);
    }

    public static CurrentUser current() {
        return find().orElseThrow(AuthException::unauthorized);
    }

    public static Optional<AuthenticatedSession> findSession() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static AuthenticatedSession currentSession() {
        return findSession().orElseThrow(AuthException::unauthorized);
    }

    public static CurrentUser requireAdmin() {
        return requireRole("ADMIN");
    }

    public static CurrentUser requireAnalyst() {
        return requireRole("ADMIN", "ANALYST");
    }

    public static CurrentUser requireRole(String... roles) {
        CurrentUser user = current();
        // Legacy controller checks are wrapped by PermissionInterceptor. Direct
        // calls outside an authorized MVC request retain their original behavior.
        if (Boolean.TRUE.equals(DYNAMIC_PERMISSION_CHECKED.get())) {
            return user;
        }
        if (roles == null || Arrays.stream(roles).noneMatch(user.role()::equals)) {
            throw AuthException.forbidden();
        }
        return user;
    }

    /** Called only after the request's endpoint permission has been enforced. */
    public static void markDynamicPermissionChecked() {
        DYNAMIC_PERMISSION_CHECKED.set(true);
    }

    /**
     * Returns true only when the resource owner is the current user. Use
     * {@link #requireOwnerOrAdmin(long)} for owner-or-administrator endpoints.
     */
    public static boolean owns(long ownerId) {
        return find().map(user -> user.id() == ownerId).orElse(false);
    }

    public static CurrentUser requireOwnerOrAdmin(long ownerId) {
        CurrentUser user = current();
        if (!user.isAdmin() && user.id() != ownerId) {
            throw AuthException.forbidden();
        }
        return user;
    }

    public static void set(AuthenticatedSession session) {
        CURRENT.set(session);
    }

    public static void clear() {
        CURRENT.remove();
        DYNAMIC_PERMISSION_CHECKED.remove();
    }

}
