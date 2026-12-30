package com.alibaba.cloud.ai.dataagent.max.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthProperties properties;

    AuthController(AuthService authService, AuthProperties properties) {
        this.authService = authService;
        this.properties = properties;
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginResponse>> login(@RequestBody LoginRequest request,
            HttpServletRequest servletRequest) {
        AuthService.LoginResult result = authService.login(request.username(), request.password(),
                servletRequest.getRemoteAddr());
        ResponseCookie cookie = ResponseCookie.from(AuthService.SESSION_COOKIE, result.rawToken())
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ofHours(properties.sessionHours()))
                .build();
        LoginResponse response = new LoginResponse(result.user(), result.csrfToken(), result.expiresAt());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(ApiResponse.ok(response));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Map<String, Boolean>>> logout(HttpServletRequest request) {
        String rawToken = (String) request.getAttribute(AuthContext.TOKEN_ATTRIBUTE);
        authService.logout(rawToken);
        ResponseCookie cookie = ResponseCookie.from(AuthService.SESSION_COOKIE, "")
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .sameSite("Strict")
                .path("/")
                .maxAge(0)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok(Map.of("loggedOut", true)));
    }

    @GetMapping("/me")
    public ApiResponse<MeResponse> me() {
        AuthenticatedSession session = AuthContext.currentSession();
        return ApiResponse.ok(new MeResponse(session.user(), session.csrfToken()));
    }

    public record LoginRequest(String username, String password) {
    }

    public record LoginResponse(CurrentUser user, String csrfToken, Instant expiresAt) {
    }

    public record MeResponse(CurrentUser user, String csrfToken) {
    }

}
