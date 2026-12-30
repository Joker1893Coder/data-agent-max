/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.cluster;

import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
@RequestMapping("/api/clusters")
public class ClusterController {

    private final ClusterService clusters;

    public ClusterController(ClusterService clusters) {
        this.clusters = clusters;
    }

    @GetMapping
    public ApiResponse<Object> list(@RequestParam(required = false) String q,
            @RequestParam(required = false) String environment, @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(clusters.clusters(q, environment, status, PageRequest.of(page, size)));
        }
        return ApiResponse.ok(clusters.clusters(q, environment, status));
    }

    @PostMapping
    public ApiResponse<ClusterService.ClusterView> create(@Valid @RequestBody ClusterBody body) {
        return ApiResponse.ok(clusters.create(body.input()));
    }

    @PutMapping("/{id}")
    public ApiResponse<ClusterService.ClusterView> update(@PathVariable long id,
            @Valid @RequestBody ClusterBody body) {
        return ApiResponse.ok(clusters.update(id, body.input()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        clusters.delete(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/{id}/nodes")
    public ApiResponse<Object> nodes(@PathVariable long id, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(clusters.nodes(id, PageRequest.of(page, size)));
        }
        return ApiResponse.ok(clusters.nodes(id));
    }

    @GetMapping("/{id}/services")
    public ApiResponse<Object> services(@PathVariable long id, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(clusters.services(id, PageRequest.of(page, size)));
        }
        return ApiResponse.ok(clusters.services(id));
    }

    @GetMapping("/{id}/operations")
    public ApiResponse<Object> operations(@PathVariable long id, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        if (PageRequest.requested(page, size)) {
            return ApiResponse.ok(clusters.operations(id, PageRequest.of(page, size)));
        }
        return ApiResponse.ok(clusters.operations(id));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<ClusterService.ConnectionTestResult> test(@PathVariable long id) {
        return ApiResponse.ok(clusters.test(id));
    }

    @PostMapping("/{id}/sync")
    public ApiResponse<ClusterService.SyncResult> sync(@PathVariable long id) {
        return ApiResponse.ok(clusters.sync(id));
    }

    @PostMapping("/{id}/start")
    public ApiResponse<ClusterService.OperationView> start(@PathVariable long id,
            @RequestBody(required = false) DryRunBody body) {
        return operation(id, "START", body);
    }

    @PostMapping("/{id}/stop")
    public ApiResponse<ClusterService.OperationView> stop(@PathVariable long id,
            @RequestBody(required = false) DryRunBody body) {
        return operation(id, "STOP", body);
    }

    @PostMapping("/{id}/restart")
    public ApiResponse<ClusterService.OperationView> restart(@PathVariable long id,
            @RequestBody(required = false) DryRunBody body) {
        return operation(id, "RESTART", body);
    }

    private ApiResponse<ClusterService.OperationView> operation(long id, String type, DryRunBody body) {
        if (body != null && Boolean.FALSE.equals(body.dryRun())) {
            throw ApiException.badRequest("当前版本仅支持 dryRun=true，不能执行真实集群状态变更");
        }
        Long operatorId = AuthContext.current().id();
        return ApiResponse.ok(clusters.dryRun(id, type, operatorId));
    }

    public record ClusterBody(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 40) String clusterType,
            @Size(max = 80) String version, @Size(max = 1000) String description,
            @Size(max = 500) String managementUrl, @Size(max = 120) String managementUsername,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Size(max = 512) String managementPassword,
            @NotBlank @Size(max = 120) String owner, @Size(max = 30) String environment,
            @Size(max = 1000) String tags) {
        ClusterService.ClusterInput input() {
            return new ClusterService.ClusterInput(name, clusterType, version, description, managementUrl,
                    managementUsername, managementPassword, owner, environment, tags);
        }
    }

    public record DryRunBody(Boolean dryRun) {
    }

}
