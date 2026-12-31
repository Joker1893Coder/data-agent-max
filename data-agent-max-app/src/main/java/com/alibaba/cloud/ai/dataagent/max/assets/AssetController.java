/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.assets;

import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.AssetDetail;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.AssetOverview;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.AssetSummary;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueEventCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueEventView;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueUpdateCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueView;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.MetadataCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.ReviewCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.ReviewView;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.SubscriptionView;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.SyncResult;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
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

/** HTTP contract for the v5 unified asset workspace. */
@RestController
@RequestMapping("/api/assets")
public class AssetController {

    private final AssetService assets;

    public AssetController(AssetService assets) {
        this.assets = assets;
    }

    @GetMapping
    public ApiResponse<PageResponse<AssetSummary>> list(@RequestParam(required = false) String q,
            @RequestParam(required = false) String assetType, @RequestParam(required = false) String domainCode,
            @RequestParam(required = false) String certification, @RequestParam(required = false) String owner,
            @RequestParam(required = false) Double minHealth, @RequestParam(required = false) Double maxHealth,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        AuthContext.current();
        return ApiResponse.ok(assets.list(q, assetType, domainCode, certification, owner, minHealth, maxHealth, page, size));
    }

    @GetMapping("/overview")
    public ApiResponse<AssetOverview> overview() {
        AuthContext.current();
        return ApiResponse.ok(assets.overview());
    }

    @PostMapping("/sync")
    public ApiResponse<SyncResult> sync() {
        AuthContext.current();
        return ApiResponse.ok(assets.sync());
    }

    @GetMapping("/{assetType}/{id}")
    public ApiResponse<AssetDetail> detail(@PathVariable String assetType, @PathVariable long id) {
        AuthContext.current();
        return ApiResponse.ok(assets.detail(assetType, id));
    }

    @PutMapping("/{assetType}/{id}")
    public ApiResponse<AssetSummary> update(@PathVariable String assetType, @PathVariable long id,
            @RequestBody MetadataCommand body) {
        AuthContext.current();
        return ApiResponse.ok(assets.updateMetadata(assetType, id, body));
    }

    @GetMapping("/issues")
    public ApiResponse<PageResponse<IssueView>> issues(@RequestParam(required = false) Long assetId,
            @RequestParam(required = false) String status, @RequestParam(required = false) String severity,
            @RequestParam(required = false) Long assigneeId, @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        AuthContext.current();
        return ApiResponse.ok(assets.issues(assetId, status, severity, assigneeId, q, page, size));
    }

    @PostMapping("/issues")
    public ApiResponse<IssueView> createIssue(@RequestBody IssueCommand body) {
        AuthContext.current();
        return ApiResponse.ok(assets.createIssue(body));
    }

    @PutMapping("/issues/{id}")
    public ApiResponse<IssueView> updateIssue(@PathVariable long id, @RequestBody IssueUpdateCommand body) {
        AuthContext.current();
        return ApiResponse.ok(assets.updateIssue(id, body));
    }

    @PostMapping("/issues/{id}/events")
    public ApiResponse<IssueEventView> addIssueEvent(@PathVariable long id, @RequestBody IssueEventCommand body) {
        AuthContext.current();
        return ApiResponse.ok(assets.addIssueEvent(id, body));
    }

    @GetMapping("/{assetType}/{id}/reviews")
    public ApiResponse<PageResponse<ReviewView>> reviews(@PathVariable String assetType, @PathVariable long id,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        AuthContext.current();
        return ApiResponse.ok(assets.reviews(assetType, id, page, size));
    }

    @PostMapping("/{assetType}/{id}/reviews")
    public ApiResponse<ReviewView> createReview(@PathVariable String assetType, @PathVariable long id,
            @RequestBody ReviewCommand body) {
        AuthContext.current();
        return ApiResponse.ok(assets.createReview(assetType, id, body));
    }

    @PostMapping("/{assetType}/{id}/subscribe")
    public ApiResponse<SubscriptionView> subscribe(@PathVariable String assetType, @PathVariable long id) {
        AuthContext.current();
        return ApiResponse.ok(assets.subscribe(assetType, id));
    }

    @DeleteMapping("/{assetType}/{id}/subscribe")
    public ApiResponse<SubscriptionView> unsubscribe(@PathVariable String assetType, @PathVariable long id) {
        AuthContext.current();
        return ApiResponse.ok(assets.unsubscribe(assetType, id));
    }
}
