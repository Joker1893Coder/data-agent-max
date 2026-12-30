/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.common.pagination;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PageRequestTest {

    @Test
    void defaultsAndOptInDetectionSupportEitherParameter() {
        assertThat(PageRequest.requested(null, null)).isFalse();
        assertThat(PageRequest.requested(2, null)).isTrue();
        assertThat(PageRequest.requested(null, 50)).isTrue();
        assertThat(PageRequest.of(null, null)).isEqualTo(new PageRequest(1, 20));
        assertThat(PageRequest.of(null, 50).offset()).isZero();
        assertThat(PageRequest.of(3, 20).offset()).isEqualTo(40);
    }

    @Test
    void sizeIsLimitedToTwoHundredAndPageStartsAtOne() {
        assertThat(PageRequest.of(1, 200).size()).isEqualTo(200);
        assertThatThrownBy(() -> PageRequest.of(1, 201)).isInstanceOf(ApiException.class)
                .hasMessageContaining("1 到 200");
        assertThatThrownBy(() -> PageRequest.of(1, 0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PageRequest.of(0, 20)).isInstanceOf(ApiException.class)
                .hasMessageContaining("从 1 开始");
    }

    @Test
    void responseCalculatesTotalPagesWithoutOverflow() {
        PageRequest request = PageRequest.of(1, 20);
        assertThat(PageResponse.of(List.of(), request, 0).totalPages()).isZero();
        assertThat(PageResponse.of(List.of(), request, 20).totalPages()).isEqualTo(1);
        assertThat(PageResponse.of(List.of(), request, 21).totalPages()).isEqualTo(2);
        assertThat(PageResponse.of(List.of(), request, Long.MAX_VALUE).totalPages()).isPositive();
    }
}
