package com.alibaba.cloud.ai.dataagent.max.security;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

import com.alibaba.cloud.ai.dataagent.max.auth.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthException;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthService;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class AuthFilter extends OncePerRequestFilter {

    private final AuthService authService;
    private final ObjectMapper objectMapper;

    public AuthFilter(AuthService authService, ObjectMapper objectMapper) {
        this.authService = authService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            if (requiresAuthentication(request)) {
                authenticate(request);
            }
            filterChain.doFilter(request, response);
        }
        catch (AuthException exception) {
            writeError(response, exception);
        }
        finally {
            AuthContext.clear();
        }
    }

    private void authenticate(HttpServletRequest request) {
        TokenSource tokenSource = resolveToken(request);
        String rawToken = tokenSource.token();
        if (rawToken == null || rawToken.isBlank()) {
            throw AuthException.unauthorized();
        }
        AuthenticatedSession session = authService.authenticate(rawToken).orElseThrow(AuthException::unauthorized);
        if (!tokenSource.bearer() && isWrite(request.getMethod())) {
            authService.verifyCsrf(session, request.getHeader(AuthService.CSRF_HEADER));
        }
        request.setAttribute(AuthContext.USER_ATTRIBUTE, session.user());
        request.setAttribute(AuthContext.SESSION_ATTRIBUTE, session);
        request.setAttribute(AuthContext.TOKEN_ATTRIBUTE, rawToken);
        request.setAttribute(AuthContext.BEARER_ATTRIBUTE, tokenSource.bearer());
        AuthContext.set(session);
    }

    private boolean requiresAuthentication(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if ("/api/auth/login".equals(path) || "/api/system/health".equals(path) || "/actuator/health".equals(path)
                || path.startsWith("/actuator/health/")) {
            return false;
        }
        return "/api".equals(path) || path.startsWith("/api/");
    }

    private static boolean isWrite(String method) {
        return switch (method.toUpperCase(Locale.ROOT)) {
            case "POST", "PUT", "PATCH", "DELETE" -> true;
            default -> false;
        };
    }

    private static TokenSource resolveToken(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return new TokenSource(authorization.substring(7).trim(), true);
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return new TokenSource(null, false);
        }
        Optional<Cookie> sessionCookie = Arrays.stream(cookies)
                .filter(cookie -> AuthService.SESSION_COOKIE.equals(cookie.getName()))
                .findFirst();
        return new TokenSource(sessionCookie.map(Cookie::getValue).orElse(null), false);
    }

    private void writeError(HttpServletResponse response, AuthException exception) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(exception.status().value());
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(exception.code(), exception.getMessage()));
    }

    private record TokenSource(String token, boolean bearer) {
    }

}
