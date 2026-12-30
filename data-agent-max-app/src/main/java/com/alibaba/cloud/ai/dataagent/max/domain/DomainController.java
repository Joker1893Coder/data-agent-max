/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.domain;

import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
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
@RequestMapping("/api/domains")
public class DomainController {

    private final DomainService domains;

    public DomainController(DomainService domains) {
        this.domains = domains;
    }

    @GetMapping
    public ApiResponse<PageResponse<DomainService.DomainView>> list(@RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(domains.listDomains(page, size));
    }

    @PostMapping
    public ApiResponse<DomainService.DomainView> create(@RequestBody DomainRequest request) {
        return ApiResponse.ok(domains.createDomain(request.code(), request.name(), request.description(),
                request.inheritGlobal()));
    }

    @PutMapping("/{code}")
    public ApiResponse<DomainService.DomainView> update(@PathVariable String code,
            @RequestBody UpdateDomainRequest request) {
        return ApiResponse.ok(domains.updateDomain(code, request.name(), request.description(), request.inheritGlobal(),
                request.enabled()));
    }

    @DeleteMapping("/{code}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable String code) {
        domains.deleteDomain(code);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @GetMapping("/{code}/documents")
    public ApiResponse<PageResponse<DomainService.DocumentView>> documents(@PathVariable String code,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(domains.listDocuments(code, page, size));
    }

    @PostMapping("/{code}/documents")
    public ApiResponse<DomainService.DocumentView> importDocument(@PathVariable String code,
            @RequestBody DocumentRequest request) {
        return ApiResponse.ok(domains.importDocument(code, request.title(), request.content(), request.tags(),
                request.sourceName(), request.docType()));
    }

    @DeleteMapping("/documents/{id}")
    public ApiResponse<Map<String, Object>> deleteDocument(@PathVariable long id) {
        int chunks = domains.deleteDocument(id);
        return ApiResponse.ok(Map.of("deleted", true, "chunksDeleted", chunks));
    }

    @GetMapping("/{code}/members")
    public ApiResponse<List<DomainService.DomainMemberView>> members(@PathVariable String code) {
        return ApiResponse.ok(domains.listMembers(code));
    }

    @PutMapping("/{code}/members/{userId}")
    public ApiResponse<DomainService.DomainMemberView> putMember(@PathVariable String code, @PathVariable long userId,
            @RequestBody MemberRequest request) {
        return ApiResponse.ok(domains.putMember(code, userId, request.accessLevel()));
    }

    @DeleteMapping("/{code}/members/{userId}")
    public ApiResponse<Map<String, Boolean>> deleteMember(@PathVariable String code, @PathVariable long userId) {
        domains.deleteMember(code, userId);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    public record DomainRequest(String code, String name, String description, Boolean inheritGlobal) {
    }

    public record UpdateDomainRequest(String name, String description, Boolean inheritGlobal, Boolean enabled) {
    }

    public record DocumentRequest(String title, String content, String tags, String sourceName, String docType) {
    }

    public record MemberRequest(String accessLevel) {
    }
}
