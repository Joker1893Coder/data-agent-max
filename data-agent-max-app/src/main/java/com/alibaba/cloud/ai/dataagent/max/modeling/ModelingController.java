/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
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
@RequestMapping("/api/modeling")
public class ModelingController {

    private final ModelingService service;

    public ModelingController(ModelingService service) {
        this.service = service;
    }

    @GetMapping("/projects")
    public ApiResponse<PageResponse<ModelProject>> projects(CurrentUser user,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(service.list(user, page, size));
    }

    @PostMapping("/projects")
    public ApiResponse<ModelProjectDetail> createProject(@RequestBody ModelingService.ProjectRequest request,
            CurrentUser user) {
        return ApiResponse.ok(service.createProject(request, user));
    }

    @GetMapping("/projects/{id}")
    public ApiResponse<ModelProjectDetail> project(@PathVariable long id, CurrentUser user) {
        return ApiResponse.ok(service.get(id, user));
    }

    @PutMapping("/projects/{id}")
    public ApiResponse<ModelProjectDetail> updateProject(@PathVariable long id,
            @RequestBody ModelingService.ProjectRequest request, CurrentUser user) {
        return ApiResponse.ok(service.updateProject(id, request, user));
    }

    @DeleteMapping("/projects/{id}")
    public ApiResponse<Map<String, Boolean>> deleteProject(@PathVariable long id, CurrentUser user) {
        service.deleteProject(id, user);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/projects/{id}/entities")
    public ApiResponse<ModelEntity> createEntity(@PathVariable long id,
            @RequestBody ModelingService.EntityRequest request, CurrentUser user) {
        return ApiResponse.ok(service.createEntity(id, request, user));
    }

    @PutMapping("/entities/{id}")
    public ApiResponse<ModelEntity> updateEntity(@PathVariable long id,
            @RequestBody ModelingService.EntityRequest request, CurrentUser user) {
        return ApiResponse.ok(service.updateEntity(id, request, user));
    }

    @DeleteMapping("/entities/{id}")
    public ApiResponse<Map<String, Boolean>> deleteEntity(@PathVariable long id, CurrentUser user) {
        service.deleteEntity(id, user);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/projects/{id}/relations")
    public ApiResponse<ModelRelation> createRelation(@PathVariable long id,
            @RequestBody ModelingService.RelationRequest request, CurrentUser user) {
        return ApiResponse.ok(service.createRelation(id, request, user));
    }

    @DeleteMapping("/relations/{id}")
    public ApiResponse<Map<String, Boolean>> deleteRelation(@PathVariable long id, CurrentUser user) {
        service.deleteRelation(id, user);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/projects/{id}/validate")
    public ApiResponse<ModelValidationResult> validate(@PathVariable long id, CurrentUser user) {
        return ApiResponse.ok(service.validate(id, user));
    }

    @PostMapping("/projects/{id}/auto-design")
    public ApiResponse<AutoDesignResult> autoDesign(@PathVariable long id, CurrentUser user) {
        return ApiResponse.ok(service.autoDesign(id, user));
    }

    @PostMapping("/projects/{id}/generate")
    public ApiResponse<ModelGeneration> generate(@PathVariable long id,
            @RequestBody ModelingService.GenerateRequest request, CurrentUser user) {
        return ApiResponse.ok(service.generate(id, request, user));
    }

    @GetMapping("/generations/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable long id, CurrentUser user) {
        ModelGeneration generation = service.generationForDownload(id, user);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(generation.downloadFilename(), StandardCharsets.US_ASCII).build();
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_PLAIN)
                .contentLength(generation.ddl().getBytes(StandardCharsets.UTF_8).length)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(generation.ddl().getBytes(StandardCharsets.UTF_8));
    }
}
