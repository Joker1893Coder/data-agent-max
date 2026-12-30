/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.fusion;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.bootstrap.FusionDemoSeedService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FusionServiceIntegrationTest {

    private JdbcTemplate jdbc;

    private FusionService fusion;

    private ExternalQueryExecutor executor;

    private FusionSqlGuard guard;

    private String metadataUrl;

    private String leftUrl;

    private String rightUrl;

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        metadataUrl = url("metadata_" + suffix);
        leftUrl = url("left_" + suffix);
        rightUrl = url("right_" + suffix);
        jdbc = new JdbcTemplate(new DriverManagerDataSource(metadataUrl, "sa", ""));
        createMetadataSchema();
        createBusinessSources();
        guard = new FusionSqlGuard();
        SecretCipher cipher = new SecretCipher() {
            @Override
            public String encrypt(String plainText) {
                return plainText;
            }

            @Override
            public String decrypt(String cipherText) {
                return cipherText;
            }
        };
        executor = new ExternalQueryExecutor(guard, cipher);
        fusion = new FusionService(jdbc, executor, guard);
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
        if (executor != null) {
            executor.close();
        }
    }

    @Test
    void realH2InnerAndLeftJoinExposeExactCountsAndIndependentTraces() {
        user(2, "ANALYST");
        long left = dataset("left", 1, "SELECT id,label FROM left_entry ORDER BY id");
        long right = dataset("right", 2, "SELECT id,right_value FROM right_entry ORDER BY id");

        FusionService.QueryView inner = fusion.query(request(left, right, "INNER", 200, 100));

        assertThat(inner.columns()).containsExactly("id", "label", "right.id", "right_value");
        assertThat(inner.leftCount()).isEqualTo(5);
        assertThat(inner.rightCount()).isEqualTo(5);
        assertThat(inner.matchedCount()).isEqualTo(5);
        assertThat(inner.returnedCount()).isEqualTo(5);
        assertThat(inner.leftNullKeyCount()).isEqualTo(1);
        assertThat(inner.rightNullKeyCount()).isEqualTo(1);
        assertThat(inner.leftDuplicateKeyCount()).isEqualTo(1);
        assertThat(inner.rightDuplicateKeyCount()).isEqualTo(1);
        assertThat(inner.leftDuplicateRowCount()).isEqualTo(1);
        assertThat(inner.rightDuplicateRowCount()).isEqualTo(1);
        assertThat(inner.leftUnmatchedCount()).isEqualTo(2);
        assertThat(inner.maxFanOut()).isEqualTo(2);
        assertThat(inner.sqlTrace()).hasSize(2);
        assertThat(inner.sqlTrace()).allSatisfy(trace -> {
            assertThat(trace.readOnly()).isTrue();
            assertThat(trace.timeoutSeconds()).isEqualTo(5);
            assertThat(trace.rowCap()).isEqualTo(200);
            assertThat(trace.sql()).doesNotContain("right_entry LEFT", "left_entry INNER");
        });
        assertThat(inner.warnings()).anyMatch(text -> text.contains("null join key"));

        FusionService.QueryView leftJoin = fusion.query(request(left, right, "LEFT", 200, 100));
        assertThat(leftJoin.matchedCount()).isEqualTo(5);
        assertThat(leftJoin.returnedCount()).isEqualTo(7);
        assertThat(leftJoin.rows()).hasSize(7);
        assertThat(leftJoin.rows().stream().filter(row -> row.get(2) == null)).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM query_audit WHERE status='SUCCEEDED'", Long.class))
                .isEqualTo(2);
    }

    @Test
    void leftAndRightJoinKeysMustBeResultColumnsAndFanOutFailsClosed() {
        user(2, "ANALYST");
        long left = dataset("left", 1, "SELECT id,label FROM left_entry");
        long right = dataset("right", 2, "SELECT id,right_value FROM right_entry");
        assertThatThrownBy(() -> fusion.query(new FusionService.QueryRequest(left, right, null, "missing", "id",
                "INNER", 200, 100))).isInstanceOf(ApiException.class)
                .hasMessageContaining("left joinKey 必须出现在结果列");
        assertThatThrownBy(() -> fusion.query(request(left, right, "INNER", 200, 1)))
                .isInstanceOf(ApiException.class).hasMessageContaining("fan-out");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM query_audit WHERE status='FAILED'", Long.class))
                .isEqualTo(2);
    }

    @Test
    void differentLeftAndRightJoinKeyAliasesAreSupported() {
        user(2, "ANALYST");
        long left = dataset("left-alias", 1, "SELECT id AS left_key,label FROM left_entry");
        long right = dataset("right-alias", 2, "SELECT id AS right_key,right_value FROM right_entry");
        FusionService.QueryView result = fusion.query(new FusionService.QueryRequest(left, right, null, "left_key",
                "right_key", "INNER", 200, 100));
        assertThat(result.matchedCount()).isEqualTo(5);
        assertThat(result.columns()).containsExactly("left_key", "label", "right_key", "right_value");
        assertThat(result.leftJoinKey()).isEqualTo("left_key");
        assertThat(result.rightJoinKey()).isEqualTo("right_key");
    }

    @Test
    void ownershipVisibilityDeletePaginationAndOverviewAreServerEnforced() {
        user(2, "ANALYST");
        long left = dataset("left", 1, "SELECT id,label FROM left_entry");
        long right = dataset("right", 2, "SELECT id,right_value FROM right_entry");
        assertThat(fusion.list()).hasSize(2);
        assertThat(fusion.list(PageRequest.of(1, 1)).total()).isEqualTo(2);
        assertThat(fusion.list(PageRequest.of(2, 1)).items()).hasSize(1);
        assertThat(fusion.overview().byType().get("H2")).isEqualTo(2);

        user(3, "ANALYST");
        assertThat(fusion.list()).isEmpty();
        assertThat(fusion.overview().total()).isZero();
        assertThatThrownBy(() -> fusion.query(request(left, right, "INNER", 200, 100)))
                .isInstanceOf(ApiException.class).hasMessageContaining("不可见");
        assertThatThrownBy(() -> fusion.delete(left)).isInstanceOf(ApiException.class)
                .hasMessageContaining("不可见");

        user(1, "ADMIN");
        assertThat(fusion.list()).hasSize(2);
        assertThat(fusion.delete(left)).containsEntry("deleted", true);
        user(2, "ANALYST");
        assertThat(fusion.list()).hasSize(1);
    }

    @Test
    void persistedLegacySqlAndJdbcConfigurationAreRevalidatedBeforeAnyExecution() {
        user(2, "ANALYST");
        String safeLeft = "SELECT id,label FROM left_entry";
        long left = dataset("left", 1, safeLeft);
        long right = dataset("right", 2, "SELECT id,right_value FROM right_entry");
        jdbc.update("UPDATE fusion_dataset SET sql_text='SELECT * FROM information_schema.tables' WHERE id=?", left);
        assertThatThrownBy(() -> fusion.query(request(left, right, "INNER", 200, 100)))
                .isInstanceOf(ApiException.class).hasMessageContaining("系统元数据");

        jdbc.update("UPDATE fusion_dataset SET sql_text=? WHERE id=?", safeLeft, left);
        jdbc.update("UPDATE datasource_config SET jdbc_url=? WHERE id=?", leftUrl + ";INIT=RUNSCRIPT FROM 'evil.sql'", 1);
        assertThatThrownBy(() -> fusion.query(request(left, right, "INNER", 200, 100)))
                .isInstanceOf(ApiException.class).hasMessageContaining("高风险参数");

        jdbc.update("UPDATE datasource_config SET jdbc_url=? WHERE id=?", leftUrl, 1);
        assertThat(fusion.query(request(left, right, "INNER", 200, 100)).matchedCount()).isEqualTo(5);
    }

    @Test
    void eachSideIsHardCappedAtTwoHundredRows() throws Exception {
        try (Connection connection = DriverManager.getConnection(leftUrl, "sa", "");
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE big_entry(id INT PRIMARY KEY,label VARCHAR(20))");
            for (int id = 1; id <= 250; id++) {
                statement.execute("INSERT INTO big_entry VALUES(" + id + ",'v" + id + "')");
            }
        }
        user(2, "ANALYST");
        long left = dataset("big-left", 1, "SELECT id,label FROM big_entry ORDER BY id");
        long right = dataset("big-right", 1, "SELECT id,label FROM big_entry ORDER BY id");
        FusionService.QueryView result = fusion.query(request(left, right, "INNER", 200, 1000));
        assertThat(result.leftCount()).isEqualTo(200);
        assertThat(result.rightCount()).isEqualTo(200);
        assertThat(result.leftTruncated()).isTrue();
        assertThat(result.rightTruncated()).isTrue();
        assertThat(result.returnedCount()).isEqualTo(200);
        assertThat(result.sqlTrace()).allSatisfy(trace -> assertThat(trace.rowCap()).isEqualTo(200));
        assertThatThrownBy(() -> fusion.query(request(left, right, "INNER", 201, 1000)))
                .isInstanceOf(ApiException.class).hasMessageContaining("1 到 200");
    }

    @Test
    void outputLimitDoesNotHideMatchedCountOrFanOut() {
        user(2, "ANALYST");
        long left = dataset("left", 1, "SELECT 1 AS id,label FROM left_entry ORDER BY label");
        long right = dataset("right", 2, "SELECT 1 AS id,right_value FROM right_entry ORDER BY right_value");
        FusionService.QueryView result = fusion.query(request(left, right, "INNER", 2, 100));
        assertThat(result.leftCount()).isEqualTo(2);
        assertThat(result.rightCount()).isEqualTo(2);
        assertThat(result.matchedCount()).isEqualTo(4);
        assertThat(result.returnedCount()).isEqualTo(2);
        assertThat(result.maxFanOut()).isEqualTo(2);
        assertThat(result.outputTruncated()).isTrue();
    }

    @Test
    void demoSeedUsesOnlyCurrentH2IsIdempotentAndPreservesEdits() {
        jdbc.update("INSERT INTO datasource_config(id,name,db_type,jdbc_url,username,enabled) VALUES(3,?,?,?,?,TRUE)",
                "内置 H2 分析库（DEMO）", "H2", metadataUrl, "sa");
        FusionDemoSeedService seed = new FusionDemoSeedService(jdbc, metadataUrl);
        seed.run(new DefaultApplicationArguments());
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fusion_dataset", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM datasource_config", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fusion_dataset WHERE name LIKE 'DEMO %'", Long.class))
                .isEqualTo(2);
        jdbc.update("UPDATE fusion_dataset SET sql_text='SELECT 1 AS customer_id' WHERE name=?",
                FusionDemoSeedService.CUSTOMER_DATASET);
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForObject("SELECT sql_text FROM fusion_dataset WHERE name=?", String.class,
                FusionDemoSeedService.CUSTOMER_DATASET)).isEqualTo("SELECT 1 AS customer_id");
        user(1, "ADMIN");
        assertThat(fusion.list()).allSatisfy(dataset -> {
            assertThat(dataset.demo()).isTrue();
            assertThat(dataset.dbType()).isEqualTo("H2");
        });
    }

    private FusionService.QueryRequest request(long left, long right, String type, int limit, int fanOut) {
        return new FusionService.QueryRequest(left, right, "id", null, null, type, limit, fanOut);
    }

    private long dataset(String name, long datasourceId, String sql) {
        return fusion.create(new FusionService.DatasetRequest(datasourceId, name, sql, true)).id();
    }

    private void user(long id, String role) {
        AuthContext.clear();
        CurrentUser user = new CurrentUser(id, "user" + id, "User " + id, role, "*");
        AuthContext.set(new AuthenticatedSession(user, "csrf", Instant.now().plusSeconds(3600)));
    }

    private void createMetadataSchema() {
        jdbc.execute("CREATE TABLE app_user(id BIGINT PRIMARY KEY,username VARCHAR(64) UNIQUE,enabled BOOLEAN)");
        jdbc.execute("CREATE TABLE datasource_config(id BIGINT PRIMARY KEY,name VARCHAR(100),db_type VARCHAR(30),"
                + "jdbc_url VARCHAR(1000),username VARCHAR(120),password_secret VARCHAR(1000),enabled BOOLEAN)");
        jdbc.execute("CREATE TABLE fusion_dataset(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "datasource_id BIGINT NOT NULL,name VARCHAR(160) NOT NULL,sql_text CLOB NOT NULL,"
                + "owner_id BIGINT NOT NULL,enabled BOOLEAN NOT NULL,created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,CONSTRAINT uq_fusion_test UNIQUE(owner_id,name))");
        jdbc.execute("CREATE TABLE query_audit(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "trace_id VARCHAR(36),user_id BIGINT,question CLOB,sql_text CLOB,status VARCHAR(20),"
                + "row_count INT,duration_ms BIGINT,model_provider VARCHAR(40),error_message VARCHAR(1000),"
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO app_user VALUES(1,'admin',TRUE),(2,'owner',TRUE),(3,'other',TRUE)");
        jdbc.update("INSERT INTO datasource_config VALUES(1,'left H2','H2',?,'sa',NULL,TRUE)", leftUrl);
        jdbc.update("INSERT INTO datasource_config VALUES(2,'right H2','H2',?,'sa',NULL,TRUE)", rightUrl);
    }

    private void createBusinessSources() throws Exception {
        try (Connection connection = DriverManager.getConnection(leftUrl, "sa", "");
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE left_entry(id INT,label VARCHAR(30))");
            statement.execute("INSERT INTO left_entry VALUES(1,'A'),(2,'B'),(2,'B2'),(NULL,'N'),(4,'D')");
        }
        try (Connection connection = DriverManager.getConnection(rightUrl, "sa", "");
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE right_entry(id INT,right_value VARCHAR(30))");
            statement.execute("INSERT INTO right_entry VALUES(1,'X'),(2,'Y'),(2,'Z'),(3,'W'),(NULL,'NR')");
        }
    }

    private String url(String name) {
        return "jdbc:h2:mem:" + name + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    }
}
