/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Small, explicit migrations for existing installations (CREATE IF NOT EXISTS is not enough). */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE - 1)
public class SchemaMigrationRunner implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    public SchemaMigrationRunner(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        jdbc.execute("ALTER TABLE model_config ADD COLUMN IF NOT EXISTS protocol VARCHAR(30) DEFAULT 'OPENAI' NOT NULL");
        jdbc.execute("ALTER TABLE model_config ADD COLUMN IF NOT EXISTS max_tokens INT DEFAULT 4096 NOT NULL");
        jdbc.execute("UPDATE model_config SET protocol='OPENAI' WHERE protocol IS NULL OR protocol=''");
        jdbc.execute("UPDATE model_config SET max_tokens=4096 WHERE max_tokens IS NULL OR max_tokens<=0");
        var roleChecks = jdbc.query("SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                + "WHERE TABLE_NAME='app_user' AND CONSTRAINT_TYPE='CHECK'", (rs, rowNum) -> rs.getString(1));
        for (String constraint : roleChecks) {
            if (constraint.matches("[A-Za-z0-9_]+") && !"chk_app_user_role".equals(constraint)) {
                jdbc.execute("ALTER TABLE app_user DROP CONSTRAINT IF EXISTS \"" + constraint + "\"");
            }
        }
        jdbc.execute("ALTER TABLE app_user ADD CONSTRAINT IF NOT EXISTS chk_app_user_role "
                + "CHECK(role IN ('ADMIN','ANALYST','VIEWER','DATA_ENGINEER','DATA_STEWARD'))");
    }
}
