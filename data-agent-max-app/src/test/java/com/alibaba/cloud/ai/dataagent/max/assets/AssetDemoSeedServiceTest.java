/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.assets;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.AssetDemoSeedService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import static org.assertj.core.api.Assertions.assertThat;

class AssetDemoSeedServiceTest {

    private AssetTestSupport.Fixture fixture;

    private AssetDemoSeedService seed;

    @BeforeEach
    void setUp() throws Exception {
        fixture = AssetTestSupport.create();
        AssetTestSupport.as(1, "admin", "ADMIN");
        seed = new AssetDemoSeedService(fixture.jdbc(), fixture.assets());
    }

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    @Test
    void seedsEightLabelledIssuesAndReviewsIdempotentlyWithoutOverwritingHumanEdits() {
        seed.run(new DefaultApplicationArguments());

        assertThat(count("asset_issue")).isEqualTo(8);
        assertThat(count("asset_review")).isEqualTo(8);
        assertThat(count("asset_issue_event")).isEqualTo(8);
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM asset_issue WHERE title LIKE '[DEMO]%'", Long.class))
                .isEqualTo(8);
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM asset_review WHERE comment LIKE '[DEMO]%'", Long.class))
                .isEqualTo(8);
        long issueId = fixture.jdbc().queryForObject("SELECT MIN(id) FROM asset_issue", Long.class);
        long assetId = fixture.jdbc().queryForObject("SELECT asset_id FROM asset_issue WHERE id=?", Long.class, issueId);
        fixture.jdbc().update("UPDATE asset_issue SET description='人工处理说明',status='CLOSED' WHERE id=?", issueId);
        fixture.jdbc().update("UPDATE asset_record SET owner='human-owner',domain_code='HR',tags='HUMAN',"
                + "certification='REJECTED' WHERE id=?", assetId);

        seed.run(new DefaultApplicationArguments());

        assertThat(count("asset_issue")).isEqualTo(8);
        assertThat(count("asset_review")).isEqualTo(8);
        assertThat(count("asset_issue_event")).isEqualTo(8);
        assertThat(fixture.jdbc().queryForObject("SELECT description FROM asset_issue WHERE id=?", String.class, issueId))
                .isEqualTo("人工处理说明");
        assertThat(fixture.jdbc().queryForObject("SELECT status FROM asset_issue WHERE id=?", String.class, issueId))
                .isEqualTo("CLOSED");
        assertThat(fixture.jdbc().queryForObject("SELECT owner FROM asset_record WHERE id=?", String.class, assetId))
                .isEqualTo("human-owner");
        assertThat(fixture.jdbc().queryForObject("SELECT certification FROM asset_record WHERE id=?", String.class, assetId))
                .isEqualTo("REJECTED");
    }

    private long count(String table) {
        return fixture.jdbc().queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }
}
