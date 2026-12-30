/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.security;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSecurityGuardTest {

    private JdbcTemplate jdbc;
    private BCryptPasswordEncoder encoder;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:prod_guard_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_user(username VARCHAR(64),password_hash VARCHAR(100),enabled BOOLEAN DEFAULT TRUE)");
        encoder = new BCryptPasswordEncoder();
    }

    @Test
    void acceptsIndependentProductionConfiguration() {
        ProductionSecurityGuard guard = guard(environment(true));
        assertThatCode(() -> guard.run(null)).doesNotThrowAnyException();
    }

    @Test
    void rejectsMissingMasterKey() {
        StandardEnvironment environment = environment(false);
        ProductionSecurityGuard guard = guard(environment);
        assertThatThrownBy(() -> guard.run(null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAX_SECRET_KEY");
    }

    @Test
    void rejectsDefaultAccountsEvenWithStrongConfiguration() {
        jdbc.update("INSERT INTO app_user(username,password_hash,enabled) VALUES('admin',?,TRUE)", encoder.encode("Admin@123"));
        ProductionSecurityGuard guard = guard(environment(true));
        assertThatThrownBy(() -> guard.run(null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("默认演示密码");
    }

    private ProductionSecurityGuard guard(StandardEnvironment environment) {
        return new ProductionSecurityGuard(environment, jdbc, encoder);
    }

    private StandardEnvironment environment(boolean withSecret) {
        StandardEnvironment environment = new StandardEnvironment();
        Map<String, Object> values = new HashMap<>();
        if (withSecret) {
            values.put("MAX_SECRET_KEY", "0123456789abcdef0123456789abcdef-production");
        }
        values.put("MAX_ADMIN_PASSWORD", "Production@2026-Secure");
        values.put("max.security.cookie-secure", "true");
        values.put("max.data.seed-enabled", "false");
        environment.getPropertySources().addFirst(new MapPropertySource("test", values));
        return environment;
    }
}
