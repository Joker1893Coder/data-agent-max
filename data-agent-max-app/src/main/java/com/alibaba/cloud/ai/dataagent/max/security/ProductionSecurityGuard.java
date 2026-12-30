/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.security;

import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** Fail-closed checks for the explicit production profile. */
@Component
@Profile("prod")
public class ProductionSecurityGuard implements ApplicationRunner {

    private final Environment environment;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;

    public ProductionSecurityGuard(Environment environment, JdbcTemplate jdbc, PasswordEncoder passwords) {
        this.environment = environment;
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    @Override
    public void run(ApplicationArguments args) {
        String secret = environment.getProperty("MAX_SECRET_KEY", "");
        if (secret.length() < 32 || secret.contains("development") || secret.contains("replace-with")) {
            throw new IllegalStateException("生产环境必须设置至少 32 字符的独立 MAX_SECRET_KEY");
        }
        String adminPassword = environment.getProperty("MAX_ADMIN_PASSWORD", "");
        if (adminPassword.length() < 12 || adminPassword.equals("Admin@123")) {
            throw new IllegalStateException("生产环境必须设置至少 12 字符的非默认 MAX_ADMIN_PASSWORD");
        }
        if (!environment.getProperty("max.security.cookie-secure", Boolean.class, false)) {
            throw new IllegalStateException("生产环境必须启用 Secure Cookie");
        }
        if (environment.getProperty("max.data.seed-enabled", Boolean.class, true)) {
            throw new IllegalStateException("生产环境禁止启用演示数据种子");
        }
        List<String> hashes = jdbc.query("SELECT password_hash FROM app_user WHERE username IN "
                + "('admin','analyst','viewer','engineer','steward')", (rs, rowNum) -> rs.getString(1));
        for (String hash : hashes) {
            if (passwords.matches("Admin@123", hash) || passwords.matches("Analyst@123", hash)
                    || passwords.matches("Viewer@123", hash) || passwords.matches("Engineer@123", hash)
                    || passwords.matches("Steward@123", hash)) {
                throw new IllegalStateException("检测到默认演示密码；请先修改密码或使用独立生产数据库");
            }
        }
        Integer demos = jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE username LIKE 'demo%' AND enabled=TRUE",
                Integer.class);
        if (demos != null && demos > 0) {
            throw new IllegalStateException("检测到启用的 demo 账号；生产启动前必须禁用或删除这些账号");
        }
    }
}
