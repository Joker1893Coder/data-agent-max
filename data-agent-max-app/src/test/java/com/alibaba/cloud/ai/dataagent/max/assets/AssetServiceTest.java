/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.assets;

import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.AssetDetail;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.AssetSummary;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueEventCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueUpdateCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.IssueView;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.MetadataCommand;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetService.ReviewCommand;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssetServiceTest {

    private AssetTestSupport.Fixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = AssetTestSupport.create();
        AssetTestSupport.as(1, "admin", "ADMIN");
        fixture.assets().sync();
    }

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    @Test
    void syncIsIdempotentAndPreservesHumanMetadata() {
        long originalCount = count("asset_record");
        assertThat(originalCount).isEqualTo(10);
        assertThat(fixture.assets().sync().created()).isZero();
        assertThat(count("asset_record")).isEqualTo(originalCount);
        long id = assetId("HIVE_TABLE:10:ods.sales_order");

        AssetSummary edited = fixture.assets().updateMetadata("HIVE_TABLE", id,
                new MetadataCommand("analyst", "SALES", "MANUAL,CURATED", "CERTIFIED", null));
        assertThat(edited.id()).isEqualTo(id);
        fixture.jdbc().update("UPDATE hive_table_asset SET description='远端新备注',owner='remote-owner',tags='REMOTE' "
                + "WHERE id=100");
        fixture.assets().sync();

        AssetSummary preserved = fixture.assets().detail("HIVE_TABLE", id).asset();
        assertThat(preserved.owner()).isEqualTo("analyst");
        assertThat(preserved.domainCode()).isEqualTo("SALES");
        assertThat(preserved.tags()).isEqualTo("MANUAL,CURATED");
        assertThat(preserved.certification()).isEqualTo("CERTIFIED");
        assertThat(preserved.description()).isEqualTo("ODS 订单物理表");
        assertThat(count("asset_record")).isEqualTo(originalCount);
        assertThat(fixture.assets().list("curated", "HIVE_TABLE", "SALES", "CERTIFIED", "analyst", 0.0, 100.0,
                1, 1).total()).isEqualTo(1);
        assertThat(fixture.assets().list(null, null, null, null, null, null, null, 2, 3).items()).hasSize(3);
        assertThat(fixture.assets().overview().qualityErrorAssets()).isEqualTo(1);
    }

    @Test
    void detailContains360EvidenceAndHealthNeverHidesQualityError() {
        long id = assetId("HIVE_TABLE:10:ods.sales_order");

        AssetDetail detail = fixture.assets().detail("HIVE_TABLE", id);

        assertThat(detail.metadata()).containsEntry("datasourceId", 10);
        assertThat(detail.columns()).hasSize(3);
        assertThat(detail.columns().get(0).hasPolicy()).as(detail.columns().toString()).isTrue();
        assertThat(detail.columns().get(0).sensitivity()).isEqualTo("RESTRICTED");
        assertThat(detail.columns().get(0).owner()).isEqualTo("steward");
        assertThat(detail.lineage().tableEdges()).hasSize(1);
        assertThat(detail.lineage().columnEdges()).hasSize(1);
        assertThat(detail.quality().status()).isEqualTo("ERROR");
        assertThat(detail.quality().passRules()).isEqualTo(1);
        assertThat(detail.quality().failedRules()).isEqualTo(1);
        assertThat(detail.quality().errorRules()).isEqualTo(1);
        assertThat(detail.quality().notRunRules()).isEqualTo(1);
        assertThat(detail.quality().errors()).anyMatch(message -> message.contains("DEMO quality timeout"));
        assertThat(detail.health().status()).isEqualTo("ERROR");
        assertThat(detail.health().score()).isLessThanOrEqualTo(59.99);
        assertThat(detail.asset().healthScore()).isEqualTo(detail.health().score());
        assertThat(detail.asset().qualityScore()).isEqualTo(detail.quality().score());
        assertThat(detail.health().errors()).anyMatch(message -> message.contains("DEMO quality timeout"));
        assertThat(detail.health().components()).hasSize(5);
        assertThat(detail.health().components()).allMatch(component -> component.explanation() != null
                && !component.explanation().isBlank());
        assertThat(detail.health().components()).anyMatch(component -> component.code().equals("QUALITY")
                && component.explanation().contains("ERROR=1"));
    }

    @Test
    void issueWorkflowIsGuardedAndEventsAreAppendOnly() {
        long assetId = assetId("SEMANTIC_VIEW:SALES_REVENUE");
        AssetTestSupport.as(2, "analyst", "ANALYST");
        IssueView created = fixture.assets().createIssue(new IssueCommand(assetId, "口径待复核", "检查净销售额口径",
                "HIGH", 2L, null));
        assertThat(created.status()).isEqualTo("OPEN");
        assertThat(created.events()).extracting("eventType").containsExactly("CREATED");
        long firstEventId = created.events().get(0).id();

        assertThatThrownBy(() -> fixture.assets().updateIssue(created.id(),
                updateWithStatus("VERIFIED"))).isInstanceOf(ApiException.class).hasMessageContaining("不允许");
        assertThat(eventCount(created.id())).isEqualTo(1);

        IssueView progress = fixture.assets().updateIssue(created.id(), updateWithStatus("IN_PROGRESS"));
        assertThat(progress.status()).isEqualTo("IN_PROGRESS");
        fixture.assets().addIssueEvent(created.id(), new IssueEventCommand("COMMENT", "已检查字段映射", null));
        fixture.assets().updateIssue(created.id(), updateWithStatus("RESOLVED"));
        fixture.assets().addIssueEvent(created.id(), new IssueEventCommand(null, "复核通过", "VERIFIED"));
        IssueView closed = fixture.assets().updateIssue(created.id(), updateWithStatus("CLOSED"));

        assertThat(closed.status()).isEqualTo("CLOSED");
        assertThat(closed.events()).hasSize(6);
        assertThat(closed.events()).extracting("eventType").containsExactly("CREATED", "STATUS_CHANGED", "COMMENT",
                "STATUS_CHANGED", "STATUS_CHANGED", "STATUS_CHANGED");
        assertThat(closed.events().get(0).id()).isEqualTo(firstEventId);
        assertThat(closed.events().get(0).comment()).isEqualTo("问题创建，初始状态 OPEN");
        assertThat(fixture.assets().issues(assetId, "CLOSED", "HIGH", 2L, "口径", 1, 10).total()).isEqualTo(1);

        AssetTestSupport.as(1, "admin", "ADMIN");
        fixture.assets().createReview("SEMANTIC_VIEW", assetId, new ReviewCommand("APPROVED", "人工复核通过"));
        assertThat(fixture.assets().detail("SEMANTIC_VIEW", assetId).asset().certification()).isEqualTo("CERTIFIED");
        assertThat(fixture.assets().reviews("SEMANTIC_VIEW", assetId, 1, 10).items()).hasSize(1);
        AssetTestSupport.as(2, "analyst", "ANALYST");
        fixture.assets().subscribe("SEMANTIC_VIEW", assetId);
        fixture.assets().subscribe("SEMANTIC_VIEW", assetId);
        assertThat(countWhere("asset_subscription", "asset_id=" + assetId)).isEqualTo(1);
        fixture.assets().unsubscribe("SEMANTIC_VIEW", assetId);
        fixture.assets().unsubscribe("SEMANTIC_VIEW", assetId);
        assertThat(countWhere("asset_subscription", "asset_id=" + assetId)).isZero();
    }

    @Test
    void ownerAdminAndDomainAclApplyToListDetailAndMutations() {
        long id = assetId("SEMANTIC_VIEW:SALES_REVENUE");
        fixture.assets().updateMetadata("SEMANTIC_VIEW", id, new MetadataCommand("hr-team", "HR", "PRIVATE", "UNCERTIFIED", null));

        AssetTestSupport.as(2, "analyst", "ANALYST");
        assertThat(fixture.assets().list(null, null, null, null, null, null, null, 1, 50).items())
                .extracting(AssetSummary::id).doesNotContain(id);
        assertThatThrownBy(() -> fixture.assets().detail("SEMANTIC_VIEW", id)).isInstanceOf(ApiException.class)
                .hasMessageContaining("权限");

        AssetTestSupport.as(1, "admin", "ADMIN");
        assertThat(fixture.assets().detail("SEMANTIC_VIEW", id).asset().domainCode()).isEqualTo("HR");
        fixture.assets().updateMetadata("SEMANTIC_VIEW", id, new MetadataCommand("analyst", "HR", "OWNER", "UNCERTIFIED", null));
        AssetTestSupport.as(2, "analyst", "ANALYST");
        assertThat(fixture.assets().detail("SEMANTIC_VIEW", id).asset().owner()).isEqualTo("analyst");
        assertThat(fixture.assets().list(null, null, "HR", null, null, null, null, 1, 20).items())
                .extracting(AssetSummary::id).contains(id);
        assertThat(fixture.assets().updateMetadata("SEMANTIC_VIEW", id,
                new MetadataCommand("analyst", "HR", "OWNER,EDITED", "IN_REVIEW", null)).tags()).isEqualTo("OWNER,EDITED");

        AssetTestSupport.as(1, "admin", "ADMIN");
        fixture.assets().updateMetadata("SEMANTIC_VIEW", id,
                new MetadataCommand("data-team", "SALES", "SHARED", "UNCERTIFIED", null));
        AssetTestSupport.as(3, "viewer", "VIEWER");
        assertThat(fixture.assets().detail("SEMANTIC_VIEW", id).asset().id()).isEqualTo(id);
        assertThatThrownBy(() -> fixture.assets().createIssue(new IssueCommand(id, "只读用户不能创建", null, null, null, null)))
                .isInstanceOf(ApiException.class).hasMessageContaining("WRITE");
        AssetTestSupport.as(2, "analyst", "ANALYST");
        assertThatThrownBy(() -> fixture.assets().updateMetadata("SEMANTIC_VIEW", id,
                new MetadataCommand("analyst", "SALES", "NO", "CERTIFIED", null))).isInstanceOf(ApiException.class)
                .hasMessageContaining("MANAGE");
        AssetTestSupport.as(4, "outsider", "ANALYST");
        assertThatThrownBy(() -> fixture.assets().detail("SEMANTIC_VIEW", id)).isInstanceOf(ApiException.class);
    }

    private IssueUpdateCommand updateWithStatus(String status) {
        return new IssueUpdateCommand(null, null, null, status, null, null, false, false);
    }

    private long assetId(String key) {
        return fixture.jdbc().queryForObject("SELECT id FROM asset_record WHERE asset_key=?", Long.class, key);
    }

    private long count(String table) {
        return fixture.jdbc().queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private long countWhere(String table, String where) {
        return fixture.jdbc().queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Long.class);
    }

    private long eventCount(long issueId) {
        return fixture.jdbc().queryForObject("SELECT COUNT(*) FROM asset_issue_event WHERE issue_id=?", Long.class, issueId);
    }
}
