/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.assets;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AssetHealthServiceTest {

    private final AssetHealthService service = new AssetHealthService();

    @Test
    void decomposesWeightsAndCapsScoreWhenQualityHasError() {
        AssetHealthService.HealthScore score = service.calculate(new AssetHealthService.HealthInput("owner", "SALES",
                "TAG", "description", "CERTIFIED", null, 1, 0, 1, 0, List.of("quality executor ERROR"), 0, 0));

        assertThat(score.status()).isEqualTo("ERROR");
        assertThat(score.score()).isEqualTo(59.99);
        assertThat(score.qualityScore()).isEqualTo(50.0);
        assertThat(score.errors()).containsExactly("quality executor ERROR");
        assertThat(score.components()).extracting(AssetHealthService.HealthComponent::code)
                .containsExactly("QUALITY", "METADATA", "OWNERSHIP", "CERTIFICATION", "ISSUES");
        assertThat(score.components()).extracting(AssetHealthService.HealthComponent::weight)
                .containsExactly(45, 15, 15, 15, 10);
        assertThat(score.components()).allMatch(component -> !component.explanation().isBlank());
    }

    @Test
    void unknownQualityIsExplicitAndDoesNotPretendToBePassingEvidence() {
        AssetHealthService.HealthScore score = service.calculate(new AssetHealthService.HealthInput(null, null, null,
                null, "UNCERTIFIED", null, 0, 0, 0, 0, List.of(), 0, 0));

        assertThat(score.qualityScore()).isEqualTo(50.0);
        assertThat(score.components().get(0).explanation()).contains("未知质量", "不代表质量已通过");
        assertThat(score.score()).isLessThan(60.0);
    }
}
