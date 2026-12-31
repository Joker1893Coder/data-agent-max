/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.aiscenario;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ai-scenarios")
public class AiScenarioController {

    private final AiScenarioService scenarios;

    public AiScenarioController(AiScenarioService scenarios) {
        this.scenarios = scenarios;
    }

    @GetMapping
    public ApiResponse<PageResponse<AiScenarioService.ScenarioView>> list(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(scenarios.list(page, size));
    }

    @GetMapping("/capabilities")
    public ApiResponse<AiScenarioService.CapabilityMap> capabilities() {
        return ApiResponse.ok(scenarios.capabilities());
    }

    @PostMapping("/{code}/run")
    public ApiResponse<AiScenarioService.RunView> run(@PathVariable String code,
            @Valid @RequestBody AiScenarioService.RunRequest request) {
        return ApiResponse.ok(scenarios.run(code, request));
    }

    @GetMapping("/runs")
    public ApiResponse<PageResponse<AiScenarioService.RunView>> runs(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String scenarioCode, @RequestParam(required = false) String domainCode) {
        return ApiResponse.ok(scenarios.runs(page, size, scenarioCode, domainCode));
    }

    @PostMapping("/evaluate")
    public ApiResponse<AiScenarioService.EvaluationBatch> evaluate(
            @Valid @RequestBody AiScenarioService.EvaluateRequest request) {
        return ApiResponse.ok(scenarios.evaluate(request));
    }

    @GetMapping("/evaluations")
    public ApiResponse<PageResponse<AiScenarioService.EvaluationView>> evaluations(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String scenarioCode) {
        return ApiResponse.ok(scenarios.evaluations(page, size, scenarioCode));
    }

}
