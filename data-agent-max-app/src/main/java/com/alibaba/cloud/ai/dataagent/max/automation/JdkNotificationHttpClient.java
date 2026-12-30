/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JdkNotificationHttpClient implements NotificationHttpClient {

    private final HttpClient client;

    public JdkNotificationHttpClient(@Value("${max.automation.notification-connect-timeout-seconds:5}") int timeout) {
        int bounded = Math.max(1, Math.min(30, timeout));
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(bounded))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public HttpResult post(URI endpoint, String jsonBody, String secret, Duration requestTimeout)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint).timeout(requestTimeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (secret != null && !secret.isBlank()) {
            builder.header("Authorization", "Bearer " + secret);
        }
        HttpResponse<Void> response = client.send(builder.build(), HttpResponse.BodyHandlers.discarding());
        return new HttpResult(response.statusCode());
    }

}
