/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.nio.charset.StandardCharsets;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/deliverables")
public class DeliverableController {

    private final DeliverableService deliverables;

    public DeliverableController(DeliverableService deliverables) {
        this.deliverables = deliverables;
    }

    @GetMapping
    public ApiResponse<PageResponse<DeliverableService.DeliverableView>> list(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(deliverables.list(page, size));
    }

    @PostMapping
    public ApiResponse<DeliverableService.DeliverableView> create(@Valid @RequestBody CreateDeliverableRequest request) {
        return ApiResponse.ok(deliverables.create(request.taskId(), request.title(), request.format()));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable long id) {
        DeliverableService.DownloadContent download = deliverables.download(id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(download.mediaType()).contentLength(download.content().length)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString()).body(download.content());
    }

    public record CreateDeliverableRequest(@NotBlank @Size(max = 36) String taskId,
            @NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 20) String format) {
    }
}
