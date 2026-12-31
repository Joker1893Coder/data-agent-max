/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import com.alibaba.cloud.ai.dataagent.max.modeling.ModelingTestSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

class ModelingDemoSeedServiceTest {

    @Test
    void seedsOneEditableProjectPerMethodIdempotently() throws Exception {
        JdbcTemplate jdbc = ModelingTestSupport.jdbc("model-demo");
        ModelingTestSupport.modelSchema(jdbc);
        ModelingDemoSeedService seed = new ModelingDemoSeedService(jdbc, new ObjectMapper());
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_project", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT methodology) FROM model_project", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_generation", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_validation WHERE status='VALID'", Long.class))
                .isEqualTo(3);

        jdbc.update("UPDATE model_entity SET description='human edit' WHERE name='fact_sales'");
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_project", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_generation", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT description FROM model_entity WHERE name='fact_sales'", String.class))
                .isEqualTo("human edit");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_generation WHERE ddl LIKE '%NEVER AUTO-EXECUTED%'",
                Long.class)).isEqualTo(3);
    }
}
