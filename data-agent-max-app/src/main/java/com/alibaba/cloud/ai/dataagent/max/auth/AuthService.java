package com.alibaba.cloud.ai.dataagent.max.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    public static final String SESSION_COOKIE = "max_session";
    public static final String CSRF_HEADER = "X-CSRF-Token";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AuthRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final LoginRateLimiter rateLimiter;
    private final Clock clock;
    private final int sessionHours;
    private final int loginMaxAttempts;
    private final Duration loginWindow;
    private final String dummyPasswordHash;

    AuthService(AuthRepository repository, PasswordEncoder passwordEncoder, LoginRateLimiter rateLimiter, Clock clock,
            AuthProperties properties) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.sessionHours = properties.sessionHours();
        this.loginMaxAttempts = properties.loginMaxAttempts();
        this.loginWindow = Duration.ofMinutes(properties.loginWindowMinutes());
        this.dummyPasswordHash = passwordEncoder.encode("not-a-real-user-password");
        if (sessionHours <= 0 || loginMaxAttempts <= 0 || loginWindow.isNegative() || loginWindow.isZero()) {
            throw new IllegalArgumentException("Session and login rate-limit durations must be positive");
        }
    }

    public LoginResult login(String username, String password, String clientKey) {
        String normalizedUsername = username == null ? "" : username.trim();
        String rateLimitKey = normalizedUsername.toLowerCase(Locale.ROOT) + "|" +
                (clientKey == null || clientKey.isBlank() ? "unknown" : clientKey);
        rateLimiter.checkAllowed(rateLimitKey, loginMaxAttempts, loginWindow);

        Optional<AuthRepository.UserRecord> result = repository.findByUsername(normalizedUsername);
        String hash = result.map(AuthRepository.UserRecord::passwordHash).orElse(dummyPasswordHash);
        boolean matches = password != null && passwordEncoder.matches(password, hash);
        if (result.isEmpty() || !matches || !result.get().enabled()) {
            rateLimiter.recordFailure(rateLimitKey, loginMaxAttempts, loginWindow);
            throw AuthException.invalidCredentials();
        }
        rateLimiter.recordSuccess(rateLimitKey);

        String rawToken = randomToken();
        String csrfToken = randomToken();
        Instant expiresAt = clock.instant().plus(Duration.ofHours(sessionHours));
        repository.insertSession(sha256(rawToken), result.get().id(), csrfToken, expiresAt);
        return new LoginResult(result.get().currentUser(), csrfToken, expiresAt, rawToken);
    }

    public Optional<AuthenticatedSession> authenticate(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return repository.findValidSession(sha256(rawToken), clock.instant())
                .map(row -> new AuthenticatedSession(row.user(), row.csrfToken(), row.expiresAt()));
    }

    public void logout(String rawToken) {
        if (rawToken != null && !rawToken.isBlank()) {
            repository.deleteSession(sha256(rawToken));
        }
    }

    public void verifyCsrf(AuthenticatedSession session, String suppliedToken) {
        if (suppliedToken == null || !MessageDigest.isEqual(session.csrfToken().getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8))) {
            throw AuthException.invalidCsrf();
        }
    }

    @Scheduled(fixedDelayString = "${max.security.cleanup-interval-ms:300000}",
            initialDelayString = "${max.security.cleanup-initial-delay-ms:60000}")
    public void cleanupExpiredSessions() {
        repository.deleteExpiredSessions(clock.instant());
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record LoginResult(CurrentUser user, String csrfToken, Instant expiresAt, String rawToken) {
    }

}
