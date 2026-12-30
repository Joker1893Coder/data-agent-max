/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/** Small per-endpoint circuit breaker: three consecutive failures open it for 30 seconds. */
@Component
public class ModelCircuitBreaker {

    private static final int FAILURE_THRESHOLD = 3;
    private static final Duration OPEN_DURATION = Duration.ofSeconds(30);

    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final Clock clock;

    public ModelCircuitBreaker() {
        this(Clock.systemUTC());
    }

    ModelCircuitBreaker(Clock clock) {
        this.clock = clock;
    }

    public void beforeRequest(String key) {
        State state = states.get(key);
        if (state != null) {
            state.beforeRequest(clock.millis());
        }
    }

    public void onSuccess(String key) {
        states.computeIfAbsent(key, ignored -> new State()).success();
    }

    public void onFailure(String key) {
        states.computeIfAbsent(key, ignored -> new State()).failure(clock.millis());
    }

    private static final class State {

        private int failures;
        private long openUntil;

        private synchronized void beforeRequest(long now) {
            if (openUntil > now) {
                throw new ModelClientException("模型服务连续失败，熔断器已暂时打开，请稍后重试或切换模型");
            }
            if (openUntil != 0) {
                failures = 0;
                openUntil = 0;
            }
        }

        private synchronized void success() {
            failures = 0;
            openUntil = 0;
        }

        private synchronized void failure(long now) {
            failures++;
            if (failures >= FAILURE_THRESHOLD) {
                openUntil = now + OPEN_DURATION.toMillis();
            }
        }

    }

}
