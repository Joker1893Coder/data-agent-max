/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/cluster-ops")
public class ClusterOpsController {

    private final ClusterOpsService operations;

    public ClusterOpsController(ClusterOpsService operations) {
        this.operations = operations;
    }

    @GetMapping("/overview")
    public ApiResponse<ClusterOpsService.Overview> overview() {
        return ApiResponse.ok(this.operations.overview());
    }

    @GetMapping("/clusters/{id}/metrics")
    public ApiResponse<PageResponse<ClusterOpsService.MetricView>> metrics(@PathVariable long id,
            @RequestParam(required = false) String metricName, @RequestParam(required = false) Long nodeId,
            @RequestParam(required = false) String serviceName,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(this.operations.metrics(id, metricName, nodeId, serviceName, from, to, page, size));
    }

    @PostMapping("/clusters/{id}/metrics")
    public ApiResponse<ClusterOpsService.IngestionResult> ingest(@PathVariable long id,
            @Valid @RequestBody MetricBatchRequest request) {
        return ApiResponse.ok(this.operations.ingest(id, request.metrics().stream().map(MetricRequest::input).toList()));
    }

    @PostMapping("/clusters/{id}/collect")
    public ApiResponse<ClusterOpsService.CollectionResult> collect(@PathVariable long id) {
        return ApiResponse.ok(this.operations.collect(id));
    }

    @GetMapping("/clusters/{id}/alerts")
    public ApiResponse<PageResponse<ClusterOpsService.AlertView>> alerts(@PathVariable long id,
            @RequestParam(required = false) String status, @RequestParam(required = false) String severity,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(this.operations.alerts(id, status, severity, page, size));
    }

    @PostMapping("/clusters/{id}/diagnose")
    public ApiResponse<ClusterOpsService.DiagnosisResult> diagnose(@PathVariable long id,
            @Valid @RequestBody(required = false) LookbackRequest request) {
        return ApiResponse.ok(this.operations.diagnose(id, request == null ? null : request.lookbackHours()));
    }

    @PostMapping("/clusters/{id}/inspections")
    public ApiResponse<ClusterOpsService.InspectionView> inspect(@PathVariable long id,
            @Valid @RequestBody(required = false) LookbackRequest request) {
        return ApiResponse.ok(this.operations.createInspection(id, request == null ? null : request.lookbackHours()));
    }

    @GetMapping("/inspections")
    public ApiResponse<PageResponse<ClusterOpsService.InspectionView>> inspections(
            @RequestParam(required = false) Long clusterId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(this.operations.inspections(clusterId, page, size));
    }

    @GetMapping("/inspections/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable String id) {
        ClusterOpsService.DownloadContent download = this.operations.downloadInspection(id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .contentLength(download.content().length).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff").body(download.content());
    }

    @GetMapping("/recommendations")
    public ApiResponse<PageResponse<ClusterOpsService.DiagnosisView>> recommendations(
            @RequestParam(required = false) Long clusterId, @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(this.operations.recommendations(clusterId, status, page, size));
    }

    @PostMapping("/recommendations/{id}/acknowledge")
    public ApiResponse<ClusterOpsService.DiagnosisView> acknowledge(@PathVariable long id,
            @Valid @RequestBody(required = false) AcknowledgeRequest request) {
        return ApiResponse.ok(this.operations.acknowledge(id, request == null ? null : request.note()));
    }

    @PutMapping("/clusters/{id}/schedule")
    public ApiResponse<ClusterOpsService.ScheduleView> schedule(@PathVariable long id,
            @Valid @RequestBody ScheduleRequest request) {
        return ApiResponse.ok(this.operations.updateSchedule(id, request.input()));
    }

    @GetMapping("/sources")
    public ApiResponse<PageResponse<ClusterOpsService.SourceView>> sources(
            @RequestParam(required = false) Long clusterId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(this.operations.sources(clusterId, page, size));
    }

    @PostMapping("/sources")
    public ApiResponse<ClusterOpsService.SourceView> createSource(@Valid @RequestBody SourceRequest request) {
        return ApiResponse.ok(this.operations.createSource(request.input()));
    }

    @DeleteMapping("/sources/{id}")
    public ApiResponse<Map<String, Boolean>> deleteSource(@PathVariable long id) {
        this.operations.deleteSource(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    public record MetricBatchRequest(
            @NotEmpty @Size(max = 500) List<@Valid MetricRequest> metrics) {
    }

    public record MetricRequest(@Positive Long nodeId, @Size(max = 120) String serviceName,
            @NotBlank @Size(max = 120) @Pattern(regexp = "[A-Za-z][A-Za-z0-9_.:-]*") String metricName,
            @NotNull Double value, @Size(max = 30) String unit, LocalDateTime recordedAt) {
        ClusterOpsService.MetricInput input() {
            return new ClusterOpsService.MetricInput(this.nodeId, this.serviceName, this.metricName, this.value,
                    this.unit, this.recordedAt);
        }
    }

    public record LookbackRequest(@Min(1) @Max(168) Integer lookbackHours) {
    }

    public record AcknowledgeRequest(@Size(max = 500) String note) {
    }

    public record ScheduleRequest(@NotNull Boolean enabled, @Min(1) @Max(168) Integer intervalHours) {
        ClusterOpsService.ScheduleInput input() {
            return new ClusterOpsService.ScheduleInput(this.enabled, this.intervalHours);
        }
    }

    public record SourceRequest(@NotNull @Positive Long clusterId, @Size(max = 30) String sourceType,
            @NotBlank @Size(max = 1000) String endpointUrl, @Size(max = 120) String username,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Size(max = 512) String password, Boolean enabled) {
        ClusterOpsService.SourceInput input() {
            return new ClusterOpsService.SourceInput(this.clusterId, this.sourceType, this.endpointUrl, this.username,
                    this.password, this.enabled);
        }
    }

}
