/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelClientJsonTest {

    private static final String SECRET = "unit-test-secret-not-a-real-key";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();

    private HttpServer server;
    private OpenAiCompatibleClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        client = new OpenAiCompatibleClient(objectMapper, new SqlExtractor(objectMapper), new ModelCircuitBreaker());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void sendsRealChatCompletionsJsonAndParsesResponse() throws Exception {
        startExchange(exchange -> {
            String content = "{\\\"sql\\\":\\\"SELECT 1 AS ok\\\",\\\"answer\\\":\\\"ok\\\"}";
            respond(exchange, 200, "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}");
        });
        String content = client.chat(connection(30), "system prompt", "用户问题");
        ModelOutput output = new SqlExtractor(objectMapper).extractPlan(content);
        assertEquals("SELECT 1 AS ok", output.sql());

        JsonNode body = objectMapper.readTree(requestBody.get());
        assertEquals("deepseek-chat", body.path("model").asText());
        assertEquals(0.1, body.path("temperature").asDouble());
        assertEquals(512, body.path("max_tokens").asInt());
        assertEquals("system", body.path("messages").get(0).path("role").asText());
        assertEquals("用户问题", body.path("messages").get(1).path("content").asText());
        assertFalse(body.path("stream").asBoolean());
        assertEquals("Bearer " + SECRET, authorization.get());
        assertEquals("/v1/chat/completions", path.get());
        assertFalse(connection(30).toString().contains(SECRET));
    }

    @Test
    void mapsAuthenticationFailureWithoutLeakingKey() {
        startExchange(exchange -> respond(exchange, 401, "{\"error\":{\"message\":\"bad key\"}}"));
        ModelClientException exception = assertThrows(ModelClientException.class,
                () -> client.chat(connection(30), "system", "question"));
        assertTrue(exception.getMessage().contains("鉴权失败"));
        assertFalse(exception.getMessage().contains(SECRET));
    }

    @Test
    void opensCircuitAfterThreeFailures() {
        startExchange(exchange -> respond(exchange, 500, "{}"));
        for (int i = 0; i < 3; i++) {
            assertThrows(ModelClientException.class, () -> client.chat(connection(30), "system", "question"));
        }
        assertEquals(3, calls.get());
        ModelClientException exception = assertThrows(ModelClientException.class,
                () -> client.chat(connection(30), "system", "question"));
        assertTrue(exception.getMessage().contains("熔断器"));
        assertEquals(3, calls.get());
    }

    @Test
    void returnsFriendlyReadTimeout() {
        server.createContext("/v1/chat/completions", exchange -> {
            capture(exchange);
            try {
                Thread.sleep(1500);
            }
            catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{}");
        });
        server.start();
        ModelClientException exception = assertThrows(ModelClientException.class,
                () -> client.chat(connection(1), "system", "question"));
        assertTrue(exception.getMessage().contains("未响应") || exception.getMessage().contains("失败"));
        assertFalse(exception.getMessage().contains(SECRET));
    }

    private ModelConnection connection(int timeoutSeconds) {
        return new ModelConnection(1L, "test", "deepseek", "deepseek-chat",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", SECRET,
                true, true, 0.1, timeoutSeconds, ModelProtocol.OPENAI, 512);
    }

    private void startExchange(ExchangeHandler handler) {
        server.createContext("/v1/chat/completions", exchange -> {
            capture(exchange);
            handler.handle(exchange);
        });
        server.start();
    }

    private void capture(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        path.set(exchange.getRequestURI().getPath());
    }

    private static void respond(HttpExchange exchange, int status, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        catch (IOException ignored) {
            // A timeout test may close the client side before the delayed response.
        }
        finally {
            exchange.close();
        }
    }

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(HttpExchange exchange) throws IOException;
    }

}
