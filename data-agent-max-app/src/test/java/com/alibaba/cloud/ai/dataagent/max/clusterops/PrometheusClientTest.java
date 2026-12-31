/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PrometheusClientTest {

    @Test
    void urlPolicyRequiresHttpsExceptLiteralLoopbackAndNeverReflectsCredentials() {
        assertThat(PrometheusClient.normalizeEndpointUrl("http://127.0.0.1:9090/"))
                .isEqualTo("http://127.0.0.1:9090");
        assertThat(PrometheusClient.normalizeEndpointUrl("https://prometheus.example.com:9090/base/"))
                .isEqualTo("https://prometheus.example.com:9090/base");
        assertThatThrownBy(() -> PrometheusClient.normalizeEndpointUrl("http://prometheus.example.com"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS");
        assertThatThrownBy(() -> PrometheusClient.normalizeEndpointUrl("https://user:do-not-leak@example.com"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("do-not-leak");
        assertThatThrownBy(() -> PrometheusClient.normalizeEndpointUrl("file:///tmp/prometheus"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PrometheusClient.normalizeEndpointUrl("https://example.com/api?token=do-not-leak"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("do-not-leak");
    }

    @Test
    void timeoutConfigurationAndConnectionStringAreBoundedAndSecretSafe() {
        assertThatThrownBy(() -> new PrometheusClient(new ObjectMapper(), 50))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("100");
        assertThatThrownBy(() -> new PrometheusClient(new ObjectMapper(), 60_001))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("60000");
        PrometheusClient.Connection connection = new PrometheusClient.Connection("http://localhost:9090", "read-user",
                "do-not-leak");
        assertThat(connection.toString()).doesNotContain("read-user", "do-not-leak").contains("password=***");
    }

}
