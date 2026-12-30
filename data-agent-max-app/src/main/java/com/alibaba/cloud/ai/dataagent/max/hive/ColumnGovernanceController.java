/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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

/** V3 column governance API. Dynamic hive:* permissions remain interceptor-enforced. */
@RestController
@RequestMapping("/api/hive")
public class ColumnGovernanceController {

    private final ColumnGovernanceService governance;

    public ColumnGovernanceController(ColumnGovernanceService governance) {
        this.governance = governance;
    }

    @GetMapping("/tables/{id}/columns")
    public ApiResponse<List<ColumnGovernanceService.ColumnView>> columns(@PathVariable long id) {
        return ApiResponse.ok(governance.columns(id));
    }

    @PutMapping("/tables/{id}/columns/{columnName}")
    public ApiResponse<ColumnGovernanceService.ColumnView> upsertPolicy(@PathVariable long id,
            @PathVariable String columnName, @Valid @RequestBody ColumnPolicyRequest request) {
        return ApiResponse.ok(governance.upsertPolicy(id, columnName, request.command()));
    }

    @GetMapping("/column-lineage")
    public ApiResponse<ColumnGovernanceService.ColumnLineageGraph> lineage(
            @RequestParam(required = false) Long datasourceId, @RequestParam(required = false) String table) {
        return ApiResponse.ok(governance.graph(datasourceId, table));
    }

    @PostMapping("/column-lineage")
    public ApiResponse<ColumnGovernanceService.ColumnLineageEdgeView> createLineage(
            @Valid @RequestBody ColumnLineageRequest request) {
        return ApiResponse.ok(governance.create(request.command()));
    }

    @GetMapping("/column-lineage/impact")
    public ApiResponse<ColumnGovernanceService.ColumnLineageImpact> impact(@RequestParam long datasourceId,
            @RequestParam String database, @RequestParam String table, @RequestParam String column,
            @RequestParam(required = false) HiveLineageService.LineageDirection direction) {
        return ApiResponse.ok(governance.impact(datasourceId, database, table, column, direction));
    }

    @GetMapping("/column-lineage/{id}")
    public ApiResponse<ColumnGovernanceService.ColumnLineageEdgeView> lineageEdge(@PathVariable long id) {
        return ApiResponse.ok(governance.edge(id));
    }

    @PutMapping("/column-lineage/{id}")
    public ApiResponse<ColumnGovernanceService.ColumnLineageEdgeView> updateLineage(@PathVariable long id,
            @Valid @RequestBody ColumnLineageRequest request) {
        return ApiResponse.ok(governance.update(id, request.command()));
    }

    @DeleteMapping("/column-lineage/{id}")
    public ApiResponse<Map<String, Boolean>> deleteLineage(@PathVariable long id) {
        governance.delete(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    public record ColumnPolicyRequest(@Size(max = 2000) String description,
            @Size(max = 30) String sensitivity, @Size(max = 80) String termCode, @Size(max = 120) String owner,
            @Size(max = 30) String reviewStatus,
            @DecimalMin("0.0") @DecimalMax("100.0") @Digits(integer = 3, fraction = 2) BigDecimal qualityScore,
            @Size(max = 1000) String tags) {
        ColumnGovernanceService.ColumnPolicyCommand command() {
            return new ColumnGovernanceService.ColumnPolicyCommand(description, sensitivity, termCode, owner,
                    reviewStatus, qualityScore, tags);
        }
    }

    public record ColumnLineageRequest(@NotNull Long datasourceId,
            @NotBlank @Size(max = 160) String sourceDatabase, @NotBlank @Size(max = 200) String sourceTable,
            @NotBlank @Size(max = 200) String sourceColumn, @NotBlank @Size(max = 160) String targetDatabase,
            @NotBlank @Size(max = 200) String targetTable, @NotBlank @Size(max = 200) String targetColumn,
            @Size(max = 2000) String expression, @NotBlank @Size(max = 50) String transformType) {
        ColumnGovernanceService.ColumnLineageCommand command() {
            return new ColumnGovernanceService.ColumnLineageCommand(datasourceId, sourceDatabase, sourceTable,
                    sourceColumn, targetDatabase, targetTable, targetColumn, expression, transformType);
        }
    }
}
