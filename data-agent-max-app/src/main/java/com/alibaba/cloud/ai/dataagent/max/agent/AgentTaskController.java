/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.agent;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.trace.TraceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent/tasks")
public class AgentTaskController {

    private final AgentTaskService tasks;

    private final TraceService traces;

    public AgentTaskController(AgentTaskService tasks, TraceService traces) {
        this.tasks = tasks;
        this.traces = traces;
    }

    @GetMapping
    public ApiResponse<PageResponse<AgentTaskService.TaskListItem>> list(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(tasks.list(page, size));
    }

    @PostMapping
    public ApiResponse<AgentTaskService.TaskDetail> create(@Valid @RequestBody CreateTaskRequest request) {
        return ApiResponse.ok(tasks.create(request.question(), request.domainCode(), request.humanReview()));
    }

    @GetMapping("/{id}")
    public ApiResponse<AgentTaskService.TaskDetail> detail(@PathVariable String id) {
        return ApiResponse.ok(tasks.get(id));
    }

    @PostMapping("/{id}/execute")
    public ApiResponse<AgentTaskService.TaskDetail> execute(@PathVariable String id) {
        return ApiResponse.ok(tasks.execute(id));
    }

    @PostMapping("/{id}/retry")
    public ApiResponse<AgentTaskService.TaskDetail> retry(@PathVariable String id) {
        return ApiResponse.ok(tasks.retry(id));
    }

    @PostMapping("/{id}/replay")
    public ApiResponse<AgentTaskService.TaskDetail> replay(@PathVariable String id) {
        return ApiResponse.ok(tasks.replay(id));
    }

    @GetMapping("/{id}/trace")
    public ApiResponse<TraceService.TraceDetail> trace(@PathVariable String id) {
        return ApiResponse.ok(traces.get(id));
    }

    public record CreateTaskRequest(@NotBlank @Size(max = 2000) String question,
            @Size(max = 80) @Pattern(regexp = "[A-Za-z0-9_-]+") String domainCode, Boolean humanReview) {
    }

}
