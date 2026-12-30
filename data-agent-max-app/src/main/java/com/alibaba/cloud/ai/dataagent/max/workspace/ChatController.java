/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chat;

    public ChatController(ChatService chat) {
        this.chat = chat;
    }

    @GetMapping("/sessions")
    public ApiResponse<List<Map<String, Object>>> sessions() {
        return ApiResponse.ok(chat.sessions());
    }

    @PostMapping("/sessions")
    public ApiResponse<Map<String, String>> createSession(@RequestBody(required = false) SessionRequest request) {
        String id = chat.newSession(request == null ? null : request.title());
        return ApiResponse.ok(Map.of("id", id));
    }

    @GetMapping("/sessions/{id}/messages")
    public ApiResponse<List<Map<String, Object>>> messages(@PathVariable String id) {
        return ApiResponse.ok(chat.messages(id));
    }

    @PostMapping("/ask")
    public ApiResponse<ChatService.ChatAnswer> ask(@Valid @RequestBody AskRequest request) {
        boolean previewOnly = request.humanReview() || Boolean.FALSE.equals(request.execute());
        return ApiResponse.ok(chat.ask(request.question(), request.sessionId(), request.modelId(), previewOnly));
    }

    @PostMapping("/messages/{id}/feedback")
    public ApiResponse<Map<String, Boolean>> feedback(@PathVariable long id, @RequestBody FeedbackRequest request) {
        chat.feedback(id, request.feedback());
        return ApiResponse.ok(Map.of("updated", true));
    }

    public record SessionRequest(@Size(max = 200) String title) {
    }

    public record AskRequest(@NotBlank @Size(max = 2000) String question, @Size(max = 36) String sessionId, Long modelId,
            Boolean execute, Boolean humanReview) {
        public AskRequest {
            if (humanReview == null) {
                humanReview = false;
            }
        }
    }

    public record FeedbackRequest(int feedback) {
    }
}
