/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.cluster;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClusterManagerClientTest {

    private HttpServer server;

    private ClusterManagerClient client;

    private String baseUrl;

    private final List<String> paths = new ArrayList<>();

    private final List<String> authorizations = new ArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            paths.add(path);
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            if (path.startsWith("/error/")) {
                respond(exchange, 500, "{\"message\":\"cm-password must not leak\"}");
                return;
            }
            String body = switch (path) {
                case "/api/v19/clusters" -> "{\"items\":[{\"name\":\"demo cluster\"}]}";
                case "/api/v19/hosts" -> "{\"items\":[{\"hostname\":\"node-01\",\"numCores\":16,"
                        + "\"totalPhysMemBytes\":34359738368,\"rackId\":\"/rack-a\",\"healthSummary\":\"GOOD\","
                        + "\"agentVersion\":\"6.3.0\",\"lastHeartbeat\":\"2026-01-01T00:00:00Z\","
                        + "\"roles\":[{\"name\":\"DATANODE\"}]}]}";
                case "/api/v19/clusters/demo%20cluster/services" -> "{\"items\":[{\"name\":\"hdfs-1\","
                        + "\"type\":\"HDFS\",\"healthSummary\":\"GOOD\",\"version\":\"6.3.0\","
                        + "\"haEnabled\":true,\"config\":{\"password\":\"do-not-store\"}}]}";
                default -> null;
            };
            if (body == null) {
                respond(exchange, 404, "{\"message\":\"not found\"}");
            }
            else {
                respond(exchange, 200, body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new ClusterManagerClient(new ObjectMapper(), 2_000);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void apiV19UsesBasicAuthAndImportsHostsAndServices() {
        ClusterManagerClient.Connection connection = new ClusterManagerClient.Connection(baseUrl, "cm-read",
                "cm-password");
        ClusterManagerClient.ConnectionCheck check = client.test(connection);
        ClusterManagerClient.ClusterSnapshot snapshot = client.fetchSnapshot(connection, "demo cluster");

        assertThat(check.status()).isEqualTo("OK");
        assertThat(check.clusters()).isEqualTo(1);
        assertThat(snapshot.nodes()).hasSize(1);
        assertThat(snapshot.nodes().get(0).hostname()).isEqualTo("node-01");
        assertThat(snapshot.nodes().get(0).cpuCores()).isEqualTo(16);
        assertThat(snapshot.nodes().get(0).memoryGb()).isEqualByComparingTo("32.00");
        assertThat(snapshot.nodes().get(0).roles()).isEqualTo("DATANODE");
        assertThat(snapshot.services()).hasSize(1);
        assertThat(snapshot.services().get(0).haEnabled()).isTrue();
        assertThat(snapshot.services().get(0).configJson()).doesNotContain("do-not-store", "cm-password");
        String expected = "Basic " + Base64.getEncoder().encodeToString("cm-read:cm-password".getBytes(StandardCharsets.UTF_8));
        assertThat(authorizations).containsOnly(expected);
        assertThat(paths).contains("/api/v19/clusters", "/api/v19/hosts",
                "/api/v19/clusters/demo%20cluster/services");
        assertThat(connection.toString()).doesNotContain("cm-password", "cm-read");
    }

    @Test
    void urlPolicyRequiresHttpsExceptLoopbackAndRejectsUrlCredentials() {
        assertThat(ClusterManagerClient.normalizeManagementUrl("http://localhost:7180/"))
                .isEqualTo("http://localhost:7180");
        assertThat(ClusterManagerClient.normalizeManagementUrl("https://cm.example.com:7180/"))
                .isEqualTo("https://cm.example.com:7180");
        assertThatThrownBy(() -> ClusterManagerClient.normalizeManagementUrl("http://cm.example.com:7180"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS");
        assertThatThrownBy(() -> ClusterManagerClient.normalizeManagementUrl("https://user:cm-password@example.com"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("cm-password");
        assertThatThrownBy(() -> ClusterManagerClient.normalizeManagementUrl("file:///tmp/cm"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void httpErrorsNeverExposeRemoteBodiesOrSecrets() {
        ClusterManagerClient.Connection connection = new ClusterManagerClient.Connection(baseUrl + "/error", "cm-read",
                "cm-password");
        assertThatThrownBy(() -> client.test(connection))
                .isInstanceOf(ClusterManagerClient.ClusterManagerException.class).hasMessage("Cloudera Manager 返回 HTTP 500")
                .hasMessageNotContaining("cm-password").hasMessageNotContaining("must not leak");
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

}
