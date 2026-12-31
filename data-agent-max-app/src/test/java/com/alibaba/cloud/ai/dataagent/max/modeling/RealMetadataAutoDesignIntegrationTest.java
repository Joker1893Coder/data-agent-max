/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveMetadataReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

class RealMetadataAutoDesignIntegrationTest {

    private final CurrentUser owner = new CurrentUser(2L, "owner", "Owner", "DATA_ENGINEER", "*");

    private JdbcTemplate jdbc;

    private JdbcTemplate sourceJdbc;

    private ModelingService service;

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:real-metadata-" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(url);
        jdbc = new JdbcTemplate(dataSource);
        ModelingTestSupport.modelSchema(jdbc);
        String sourceUrl = "jdbc:h2:mem:source-metadata-" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        JdbcDataSource sourceDataSource = new JdbcDataSource();
        sourceDataSource.setURL(sourceUrl);
        sourceJdbc = new JdbcTemplate(sourceDataSource);
        sourceJdbc.execute("CREATE TABLE customer(customer_id BIGINT PRIMARY KEY,customer_name VARCHAR(100))");
        sourceJdbc.execute("CREATE TABLE orders(order_id BIGINT PRIMARY KEY,customer_id BIGINT NOT NULL,"
                + "amount DECIMAL(18,2) NOT NULL)");
        jdbc.update("INSERT INTO datasource_config(id,db_type,jdbc_url,username,password_secret,enabled,last_test_status) "
                + "VALUES(10,'H2',?,'','',TRUE,'SUCCESS')", sourceUrl);
        SecretCipher plain = new SecretCipher() {
            public String encrypt(String value) { return value; }
            public String decrypt(String value) { return value; }
        };
        JdbcModelMetadataReader reader = new JdbcModelMetadataReader(jdbc, plain, new HiveMetadataReader(null, 6));
        service = new ModelingService(new ModelingRepository(jdbc, new ObjectMapper()), new ModelValidator(),
                new ModelDdlGenerator(), reader, new ModelAutoDesigner());
    }

    @Test
    void readsRealJdbcMetadataForAllThreeMethods() {
        for (String method : List.of("KIMBALL", "SNOWFLAKE", "DATA_VAULT")) {
            ModelProjectDetail created = service.createProject(new ModelingService.ProjectRequest("auto_" + method,
                    method, method, null, 10L, "PUBLIC", null), owner);
            AutoDesignResult result = service.autoDesign(created.project().id(), owner);
            assertThat(result.sourceTableCount()).isEqualTo(2);
            assertThat(result.assumptions()).anyMatch(value -> value.contains("DatabaseMetaData"));
            ModelValidationResult validation = service.validate(created.project().id(), owner);
            assertThat(validation.findings()).as(method + " findings: " + validation.findings()).isEmpty();
            assertThat(validation.valid()).isTrue();
            assertThat(service.generate(created.project().id(), new ModelingService.GenerateRequest("H2"), owner).ddl())
                    .contains("NEVER AUTO-EXECUTED");
        }
        // Metadata reads did not create, alter or query application data through generated DDL.
        assertThat(sourceJdbc.queryForObject("SELECT COUNT(*) FROM customer", Long.class)).isZero();
        assertThat(sourceJdbc.queryForObject("SELECT COUNT(*) FROM orders", Long.class)).isZero();
    }
}
