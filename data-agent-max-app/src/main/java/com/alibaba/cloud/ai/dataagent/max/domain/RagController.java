/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.domain;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/fusion/rag")
public class RagController {

    private final RagService rag;

    public RagController(RagService rag) {
        this.rag = rag;
    }

    @PostMapping
    public ApiResponse<RagService.RagResponse> ask(@RequestBody RagService.RagRequest request) {
        return ApiResponse.ok(rag.ask(request));
    }

    @GetMapping("/sessions/{id}")
    public ApiResponse<RagService.RagSessionView> session(@PathVariable String id) {
        return ApiResponse.ok(rag.session(id));
    }
}
