/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/deliverables")
public class ForecastController {

    private final ForecastService forecasts;

    public ForecastController(ForecastService forecasts) {
        this.forecasts = forecasts;
    }

    @PostMapping("/forecast")
    public ApiResponse<ForecastService.ForecastResponse> forecast(@Valid @RequestBody ForecastRequest request) {
        return ApiResponse.ok(forecasts.forecast(request.taskId(), request.months(), request.domainCode(),
                com.alibaba.cloud.ai.dataagent.max.auth.AuthContext.current()));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ForecastRequest(@NotBlank @Size(max = 36) String taskId, @NotNull @Min(1) @Max(6) Integer months,
            @Size(max = 80) String domainCode) {
    }
}
