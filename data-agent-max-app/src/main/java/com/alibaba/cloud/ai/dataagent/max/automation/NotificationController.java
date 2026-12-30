/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/skills/notifications")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    public ApiResponse<PageResponse<NotificationService.NotificationChannelView>> list(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(notifications.list(page, size));
    }

    @PostMapping
    public ApiResponse<NotificationService.NotificationChannelView> create(
            @Valid @RequestBody NotificationRequest request) {
        return ApiResponse.ok(notifications.create(new NotificationService.NotificationInput(request.name(),
                request.channelType(), request.endpointUrl(), request.secret(), request.enabled())));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<NotificationService.DeliveryView> test(@PathVariable long id,
            @RequestBody(required = false) TestNotificationRequest request) {
        return ApiResponse.ok(notifications.test(id, request != null && Boolean.TRUE.equals(request.dryRun()),
                request == null ? null : request.message()));
    }

    public record NotificationRequest(@NotBlank @Size(max = 160) String name,
            @NotBlank @Size(max = 40) String channelType, @Size(max = 1000) String endpointUrl,
            @Size(max = 1000) String secret, Boolean enabled) {
    }

    public record TestNotificationRequest(Boolean dryRun, @Size(max = 4000) String message) {
    }

}
