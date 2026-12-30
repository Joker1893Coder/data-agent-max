/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/skills")
public class SkillController {

    private final SkillService skills;

    public SkillController(SkillService skills) {
        this.skills = skills;
    }

    @GetMapping
    public ApiResponse<PageResponse<SkillService.SkillView>> list(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(skills.list(page, size));
    }

    @PostMapping
    public ApiResponse<SkillService.SkillView> create(@Valid @RequestBody SkillRequest request) {
        return ApiResponse.ok(skills.create(input(request)));
    }

    @PutMapping("/{id}")
    public ApiResponse<SkillService.SkillView> update(@PathVariable long id,
            @Valid @RequestBody SkillRequest request) {
        return ApiResponse.ok(skills.update(id, input(request)));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        skills.delete(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/run")
    public ApiResponse<SkillService.SkillRunView> run(@PathVariable long id) {
        return ApiResponse.ok(skills.run(id));
    }

    @PostMapping("/runs/{runId}/rerun")
    public ApiResponse<SkillService.SkillRunView> rerun(@PathVariable long runId) {
        return ApiResponse.ok(skills.rerun(runId));
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<SkillService.ApprovalView> publish(@PathVariable long id) {
        return ApiResponse.ok(skills.publish(id));
    }

    @GetMapping("/{id}/runs")
    public ApiResponse<PageResponse<SkillService.SkillRunView>> runs(@PathVariable long id,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(skills.runs(id, page, size));
    }

    @GetMapping("/approvals")
    public ApiResponse<PageResponse<SkillService.ApprovalView>> approvals(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(skills.approvals(page, size));
    }

    @PostMapping("/approvals/{id}/approve")
    public ApiResponse<SkillService.ApprovalView> approve(@PathVariable long id,
            @RequestBody(required = false) ApprovalDecisionRequest request) {
        return ApiResponse.ok(skills.approve(id, request == null ? null : request.reason()));
    }

    @PostMapping("/approvals/{id}/reject")
    public ApiResponse<SkillService.ApprovalView> reject(@PathVariable long id,
            @RequestBody(required = false) ApprovalDecisionRequest request) {
        return ApiResponse.ok(skills.reject(id, request == null ? null : request.reason()));
    }

    private static SkillService.SkillInput input(SkillRequest request) {
        return new SkillService.SkillInput(request.code(), request.name(), request.skillType(), request.definition(),
                request.domainCode(), request.intervalSeconds(), request.enabled());
    }

    public record SkillRequest(@NotBlank @Size(max = 80) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]*") String code,
            @NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 40) String skillType,
            @NotNull Map<String, Object> definition,
            @Size(max = 80) @Pattern(regexp = "[A-Za-z0-9_-]+") String domainCode,
            @NotNull @Min(10) @Max(604800) Integer intervalSeconds, Boolean enabled) {
    }

    public record ApprovalDecisionRequest(@Size(max = 1000) String reason) {
    }

}
