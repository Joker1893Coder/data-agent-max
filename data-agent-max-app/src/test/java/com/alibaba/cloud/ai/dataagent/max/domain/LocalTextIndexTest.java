/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LocalTextIndexTest {

    @Test
    void hashesDeterministicallyInto128NormalizedDimensions() {
        double[] first = LocalTextIndex.vector("净销售额 按区域分析 revenue");
        double[] second = LocalTextIndex.vector("净销售额 按区域分析 revenue");

        assertThat(first).hasSize(128).containsExactly(second);
        assertThat(java.util.Arrays.stream(first).anyMatch(value -> value != 0)).isTrue();
        double norm = 0;
        for (double value : first) {
            norm += value * value;
        }
        assertThat(norm).isCloseTo(1, org.assertj.core.data.Offset.offset(0.000001));
        assertThat(LocalTextIndex.cosine(first, second)).isCloseTo(1,
                org.assertj.core.data.Offset.offset(0.000001));
    }

    @Test
    void chineseBigramsProvideStableLexicalEvidence() {
        assertThat(LocalTextIndex.tokens("净销售额")).contains("净销", "销售", "售额");
        assertThat(LocalTextIndex.lexicalScore(LocalTextIndex.tokens("销售额怎么计算"),
                LocalTextIndex.tokens("净销售额使用订单净金额计算"))).isGreaterThan(0);
    }
}
