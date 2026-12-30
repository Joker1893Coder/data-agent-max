/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.governance;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import jakarta.validation.Valid;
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
@RequestMapping("/api/governance")
public class GovernanceController {

    private final GovernanceService governance;

    public GovernanceController(GovernanceService governance) {
        this.governance = governance;
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview() {
        AuthContext.current();
        return ApiResponse.ok(governance.overview());
    }

    @GetMapping("/domains")
    public ApiResponse<List<Map<String, Object>>> domains() {
        AuthContext.current();
        return ApiResponse.ok(governance.domains());
    }

    @PostMapping("/domains")
    public ApiResponse<Map<String, Object>> createDomain(@Valid @RequestBody DomainBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.createDomain(body.input()));
    }

    @PutMapping("/domains/{id}")
    public ApiResponse<Map<String, Object>> updateDomain(@PathVariable long id, @Valid @RequestBody DomainBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.updateDomain(id, body.input()));
    }

    @DeleteMapping("/domains/{id}")
    public ApiResponse<Map<String, Boolean>> deleteDomain(@PathVariable long id) {
        AuthContext.current();
        governance.deleteDomain(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/glossary")
    public ApiResponse<List<Map<String, Object>>> glossary(@RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) Long domainId) {
        AuthContext.current();
        return ApiResponse.ok(governance.glossary(q, domainId));
    }

    @PostMapping("/glossary")
    public ApiResponse<Map<String, Object>> createGlossary(@Valid @RequestBody GlossaryBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.createGlossary(body.input()));
    }

    @PutMapping("/glossary/{id}")
    public ApiResponse<Map<String, Object>> updateGlossary(@PathVariable long id, @Valid @RequestBody GlossaryBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.updateGlossary(id, body.input()));
    }

    @DeleteMapping("/glossary/{id}")
    public ApiResponse<Map<String, Boolean>> deleteGlossary(@PathVariable long id) {
        AuthContext.current();
        governance.deleteGlossary(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/quality/rules")
    public ApiResponse<List<Map<String, Object>>> rules(@RequestParam(required = false) Long datasourceId,
            @RequestParam(required = false) String table) {
        AuthContext.current();
        return ApiResponse.ok(governance.rules(datasourceId, table));
    }

    @PostMapping("/quality/rules")
    public ApiResponse<Map<String, Object>> createRule(@Valid @RequestBody RuleBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.createRule(body.input()));
    }

    @PutMapping("/quality/rules/{id}")
    public ApiResponse<Map<String, Object>> updateRule(@PathVariable long id, @Valid @RequestBody RuleBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.updateRule(id, body.input()));
    }

    @DeleteMapping("/quality/rules/{id}")
    public ApiResponse<Map<String, Boolean>> deleteRule(@PathVariable long id) {
        AuthContext.current();
        governance.deleteRule(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/quality/evaluate")
    public ApiResponse<Map<String, Object>> evaluate(@RequestBody(required = false) EvaluateBody body) {
        AuthContext.current();
        return ApiResponse.ok(governance.evaluate(body == null ? null : body.ruleId()));
    }

    @GetMapping("/quality/results")
    public ApiResponse<Object> results(@RequestParam(required = false) Long ruleId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        AuthContext.current();
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(governance.results(ruleId, PageRequest.of(page, size)));
        }
        return ApiResponse.ok(governance.results(ruleId, limit));
    }

    public record DomainBody(@NotBlank @Size(max = 80) String code, @NotBlank @Size(max = 120) String name,
            @Size(max = 1000) String description, @NotBlank @Size(max = 120) String owner,
            @Pattern(regexp = "LOW|NORMAL|HIGH|CRITICAL") String criticality) {
        GovernanceService.DomainInput input() {
            return new GovernanceService.DomainInput(code, name, description, owner, criticality);
        }
    }

    public record GlossaryBody(@NotNull Long domainId, @NotBlank @Size(max = 80) String termCode,
            @NotBlank @Size(max = 160) String termName, @NotBlank @Size(max = 100000) String definition,
            @Size(max = 1000) String synonyms, @Size(max = 1000) String physicalMapping,
            @NotBlank @Size(max = 120) String owner, Boolean certified) {
        GovernanceService.GlossaryInput input() {
            return new GovernanceService.GlossaryInput(domainId, termCode, termName, definition, synonyms,
                    physicalMapping, owner, certified);
        }
    }

    public record RuleBody(Long datasourceId, @NotBlank @Size(max = 160) String databaseName,
            @NotBlank @Size(max = 200) String tableName, @NotBlank @Size(max = 160) String ruleName,
            @NotBlank @Size(max = 40) String ruleType, @NotBlank @Size(max = 2000) String expression,
            @NotNull BigDecimal thresholdValue, @Pattern(regexp = "INFO|WARN|ERROR|CRITICAL") String severity,
            @NotBlank @Size(max = 120) String owner, Boolean enabled) {
        GovernanceService.RuleInput input() {
            return new GovernanceService.RuleInput(datasourceId, databaseName, tableName, ruleName, ruleType,
                    expression, thresholdValue, severity, owner, enabled);
        }
    }

    public record EvaluateBody(Long ruleId) {
    }
}
