/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.permission;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Seeds missing default policies without overwriting administrator customizations. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class PermissionDemoSeedService implements ApplicationRunner {

    private final PermissionRepository permissions;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final Environment environment;
    private final boolean demoRoleUsersEnabled;

    PermissionDemoSeedService(PermissionRepository permissions, JdbcTemplate jdbc, PasswordEncoder passwordEncoder,
            Environment environment, @Value("${max.security.demo-role-users-enabled:true}") boolean demoRoleUsersEnabled) {
        this.permissions = permissions;
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.environment = environment;
        this.demoRoleUsersEnabled = demoRoleUsersEnabled;
    }

    @Override
    @Transactional
    public synchronized void run(ApplicationArguments arguments) {
        for (String role : PermissionCatalog.roles()) {
            for (String resource : PermissionCatalog.resources()) {
                for (String action : PermissionCatalog.actions()) {
                    permissions.insertMissing(role, resource, action,
                            PermissionCatalog.defaultAllowed(role, resource, action));
                }
            }
        }
        if (demoRoleUsersEnabled && environment.acceptsProfiles(Profiles.of("dev"))) {
            insertUserIfMissing("engineer", "数据工程师", "Engineer@123", PermissionCatalog.DATA_ENGINEER);
            insertUserIfMissing("steward", "数据治理员", "Steward@123", PermissionCatalog.DATA_STEWARD);
        }
    }

    private void insertUserIfMissing(String username, String displayName, String password, String role) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE username=?", Integer.class, username);
        if (count != null && count > 0) {
            return;
        }
        jdbc.update("INSERT INTO app_user(username,display_name,password_hash,role,region_scope,enabled) "
                + "VALUES(?,?,?,?,'*',TRUE)", username, displayName, passwordEncoder.encode(password), role);
    }

}
