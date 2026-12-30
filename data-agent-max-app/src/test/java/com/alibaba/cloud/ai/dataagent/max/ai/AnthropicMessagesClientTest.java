/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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

class AnthropicMessagesClientTest {

    private static final String SECRET = "fake-http-test-key-not-for-any-provider";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> apiKey = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> version = new AtomicReference<>();

    private HttpServer server;
    private AnthropicMessagesClient client;
    private ProtocolRoutingModelClient routingClient;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        SqlExtractor extractor = new SqlExtractor(objectMapper);
        client = new AnthropicMessagesClient(objectMapper, extractor, new ModelCircuitBreaker());
        routingClient = new ProtocolRoutingModelClient(
                new OpenAiCompatibleClient(objectMapper, extractor, new ModelCircuitBreaker()), client);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void kimiCodingUsesRealMessagesHttpAndConcatenatesTextBlocks() throws Exception {
        start(exchange -> respond(exchange, 200, "{\"content\":["
                + "{\"type\":\"text\",\"text\":\"第一段\"},"
                + "{\"type\":\"tool_use\",\"text\":\"不得包含\"},"
                + "{\"type\":\"text\",\"text\":\"第二段\"}]}"));

        String answer = routingClient.chat(connection("kimi", "k3-pro", "/coding/", 20),
                "system prompt", "请解读表");
        assertEquals("第一段\n第二段", answer);
        assertEquals("/coding/v1/messages", path.get());
        assertEquals(SECRET, apiKey.get());
        assertEquals("Bearer " + SECRET, authorization.get());
        assertEquals("2023-06-01", version.get());

        JsonNode json = objectMapper.readTree(body.get());
        assertEquals("k3-pro", json.path("model").asText());
        assertEquals(777, json.path("max_tokens").asInt());
        assertEquals("system prompt", json.path("system").asText());
        assertEquals("user", json.path("messages").get(0).path("role").asText());
        assertEquals("请解读表", json.path("messages").get(0).path("content").asText());
        assertFalse(json.has("stream"));
    }

    @Test
    void miniMaxM4UsesAnthropicBaseAndParsesFirstTextBlock() throws Exception {
        start(exchange -> respond(exchange, 200,
                "{\"content\":[{\"type\":\"text\",\"text\":\"MiniMax fake response\"}]}"));
        String answer = client.chat(connection("minimax", "MiniMax-M4", "/anthropic", 20),
                "system", "question");
        assertEquals("MiniMax fake response", answer);
        assertEquals("/anthropic/v1/messages", path.get());
        assertEquals("MiniMax-M4", objectMapper.readTree(body.get()).path("model").asText());
    }

    @Test
    void existingMessagesPathIsNotDuplicated() throws Exception {
        start(exchange -> respond(exchange, 200,
                "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}"));
        assertEquals("ok", client.chat(connection("custom", "compatible", "/v1/messages/", 20), "s", "u"));
        assertEquals("/v1/messages", path.get());
        assertEquals("https://api.kimi.com/coding/v1/messages",
                AnthropicMessagesClient.endpoint("https://api.kimi.com/coding/").toString());
        assertEquals("https://api.minimaxi.com/anthropic/v1/messages",
                AnthropicMessagesClient.endpoint("https://api.minimaxi.com/anthropic").toString());
    }

    @Test
    void rejectsInsecureRemoteHttpAndNeverLeaksKeyInErrors() {
        ModelClientException insecure = assertThrows(ModelClientException.class,
                () -> client.chat(connection("kimi", "k3-pro", "http://example.com", 20), "s", "u"));
        assertTrue(insecure.getMessage().contains("HTTPS"));
        assertFalse(insecure.getMessage().contains(SECRET));

        start(exchange -> respond(exchange, 401, "{\"error\":{\"message\":\"" + SECRET + "\"}}"));
        ModelConnection connection = connection("kimi", "k3-pro", "/coding", 20);
        ModelClientException failure = assertThrows(ModelClientException.class,
                () -> client.chat(connection, "s", "u"));
        assertTrue(failure.getMessage().contains("鉴权失败"));
        assertFalse(failure.getMessage().contains(SECRET));
        assertFalse(connection.toString().contains(SECRET));
    }

    @Test
    void anthropicReadTimeoutHasSafeMessage() {
        start(exchange -> {
            try {
                Thread.sleep(1200);
            }
            catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{}");
        });
        ModelClientException timeout = assertThrows(ModelClientException.class,
                () -> client.chat(connection("minimax", "MiniMax-M4", "/anthropic", 1), "s", "u"));
        assertTrue(timeout.getMessage().contains("未响应") || timeout.getMessage().contains("失败"));
        assertFalse(timeout.getMessage().contains(SECRET));
    }

    private ModelConnection connection(String provider, String model, String basePath, int timeout) {
        String base = basePath.startsWith("http") ? basePath
                : "http://127.0.0.1:" + server.getAddress().getPort() + basePath;
        return new ModelConnection(1L, "fake", provider, model, base, SECRET, true, true,
                0.2, timeout, ModelProtocol.ANTHROPIC, 777);
    }

    private void start(ExchangeHandler handler) {
        server.createContext("/", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            path.set(exchange.getRequestURI().getPath());
            apiKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            version.set(exchange.getRequestHeaders().getFirst("anthropic-version"));
            handler.handle(exchange);
        });
        server.start();
    }

    private static void respond(HttpExchange exchange, int status, String content) {
        try {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        catch (IOException ignored) {
            // The timeout test closes the client before the delayed response.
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
