package com.alibaba.cloud.ai.dataagent.max.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

@Component
public class LoginRateLimiter {

    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginRateLimiter(Clock clock) {
        this.clock = clock;
    }

    public void checkAllowed(String key, int maximumAttempts, Duration window) {
        Attempts current = attempts.get(key);
        Instant now = clock.instant();
        if (current == null) {
            return;
        }
        if (!current.windowStarted().plus(window).isAfter(now)) {
            attempts.remove(key, current);
            return;
        }
        if (current.failures() >= maximumAttempts) {
            throw AuthException.tooManyAttempts();
        }
    }

    public void recordFailure(String key, int maximumAttempts, Duration window) {
        Instant now = clock.instant();
        attempts.compute(key, (ignored, current) -> {
            if (current == null || !current.windowStarted().plus(window).isAfter(now)) {
                return new Attempts(1, now);
            }
            return new Attempts(Math.min(maximumAttempts, current.failures() + 1), current.windowStarted());
        });
        if (attempts.size() > 10_000) {
            attempts.entrySet().removeIf(entry -> !entry.getValue().windowStarted().plus(window).isAfter(now));
        }
    }

    public void recordSuccess(String key) {
        attempts.remove(key);
    }

    private record Attempts(int failures, Instant windowStarted) {
    }

}
