/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import jakarta.validation.Valid;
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

/** Dynamic hive:* permissions are enforced fail-closed by the shared security interceptor. */
@RestController
@RequestMapping("/api/hive")
public class HiveController {

    private final HiveService hive;

    private final HiveLineageService lineage;

    public HiveController(HiveService hive, HiveLineageService lineage) {
        this.hive = hive;
        this.lineage = lineage;
    }

    @GetMapping("/datasources")
    public ApiResponse<List<HiveService.HiveDatasourceView>> datasources() {
        return ApiResponse.ok(hive.listDatasources());
    }

    @PostMapping("/datasources/{id}/sync")
    public ApiResponse<HiveService.HiveSyncResult> sync(@PathVariable long id) {
        return ApiResponse.ok(hive.sync(id));
    }

    @GetMapping("/tables")
    public ApiResponse<Object> tables(@RequestParam(required = false) Long datasourceId,
            @RequestParam(required = false) String database, @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(hive.listTables(datasourceId, database, q, PageRequest.of(page, size)));
        }
        return ApiResponse.ok(hive.listTables(datasourceId, database, q));
    }

    @GetMapping("/tables/{id}")
    public ApiResponse<HiveService.HiveTableView> table(@PathVariable long id) {
        return ApiResponse.ok(hive.table(id));
    }

    @PutMapping("/tables/{id}/description")
    public ApiResponse<HiveService.HiveTableView> description(@PathVariable long id,
            @Valid @RequestBody DescriptionRequest request) {
        return ApiResponse.ok(hive.updateDescription(id, request.description()));
    }

    @PostMapping("/tables/{id}/interpret")
    public ApiResponse<HiveService.HiveTableInterpretation> interpret(@PathVariable long id,
            @RequestBody(required = false) InterpretRequest request) {
        return ApiResponse.ok(hive.interpret(id, request == null ? null : request.modelId()));
    }

    @GetMapping("/lineage")
    public ApiResponse<HiveLineageService.LineageGraph> lineage(
            @RequestParam(required = false) Long datasourceId, @RequestParam(required = false) String table) {
        return ApiResponse.ok(lineage.graph(datasourceId, table));
    }

    @PostMapping("/lineage")
    public ApiResponse<HiveLineageService.LineageEdgeView> createLineage(
            @Valid @RequestBody LineageRequest request) {
        return ApiResponse.ok(lineage.create(request.command()));
    }

    @PutMapping("/lineage/{id}")
    public ApiResponse<HiveLineageService.LineageEdgeView> updateLineage(@PathVariable long id,
            @Valid @RequestBody LineageRequest request) {
        return ApiResponse.ok(lineage.update(id, request.command()));
    }

    @DeleteMapping("/lineage/{id}")
    public ApiResponse<Map<String, Boolean>> deleteLineage(@PathVariable long id) {
        lineage.delete(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/lineage/impact")
    public ApiResponse<HiveLineageService.LineageImpact> impact(@RequestParam long datasourceId,
            @RequestParam String database, @RequestParam String table,
            @RequestParam(required = false) HiveLineageService.LineageDirection direction) {
        return ApiResponse.ok(lineage.impact(datasourceId, database, table, direction));
    }

    public record DescriptionRequest(@NotNull @Size(max = 4000) String description) {
    }

    public record InterpretRequest(Long modelId) {
    }

    public record LineageRequest(@NotNull Long datasourceId, @NotBlank @Size(max = 160) String sourceDatabase,
            @NotBlank @Size(max = 200) String sourceTable, @NotBlank @Size(max = 160) String targetDatabase,
            @NotBlank @Size(max = 200) String targetTable, @NotBlank @Size(max = 50) String transformType,
            @Size(max = 8000) String transformSql, Double confidence) {
        HiveLineageService.LineageCommand command() {
            return new HiveLineageService.LineageCommand(datasourceId, sourceDatabase, sourceTable, targetDatabase,
                    targetTable, transformType, transformSql, confidence);
        }
    }
}
