package com.alibaba.cloud.ai.dataagent.max.auth;

import org.springframework.http.HttpStatus;

public class AuthException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public AuthException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static AuthException unauthorized() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
    }

    public static AuthException invalidCredentials() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid username or password");
    }

    public static AuthException forbidden() {
        return new AuthException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions");
    }

    public static AuthException invalidCsrf() {
        return new AuthException(HttpStatus.FORBIDDEN, "CSRF_TOKEN_INVALID", "Missing or invalid CSRF token");
    }

    public static AuthException tooManyAttempts() {
        return new AuthException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMITED",
                "Too many login attempts; try again later");
    }

    public static AuthException badRequest(String message) {
        return new AuthException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    public static AuthException notFound(String message) {
        return new AuthException(HttpStatus.NOT_FOUND, "NOT_FOUND", message);
    }

    public static AuthException conflict(String message) {
        return new AuthException(HttpStatus.CONFLICT, "CONFLICT", message);
    }

}
