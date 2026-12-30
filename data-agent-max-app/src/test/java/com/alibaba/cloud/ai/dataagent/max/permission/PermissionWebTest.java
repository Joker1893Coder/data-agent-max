/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.permission;

import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = { "max.data.seed-enabled=false", "max.security.demo-role-users-enabled=false",
        "spring.datasource.url=jdbc:h2:mem:permission-web-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PermissionWebTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private PermissionDemoSeedService seed;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping requestMappings;

    @BeforeEach
    void resetPoliciesAndUsers() {
        jdbc.update("DELETE FROM auth_session");
        jdbc.update("DELETE FROM query_audit");
        jdbc.update("DELETE FROM chat_message");
        jdbc.update("DELETE FROM chat_session");
        jdbc.update("DELETE FROM dashboard_config");
        jdbc.update("DELETE FROM role_policy");
        jdbc.update("DELETE FROM app_user");
        seed.run(new DefaultApplicationArguments());
        String hash = passwordEncoder.encode("Test@12345");
        insertUser(1, "admin", "ADMIN", "*", hash);
        insertUser(2, "analyst", "ANALYST", "*", hash);
        insertUser(3, "viewer", "VIEWER", "华东,华南", hash);
        insertUser(4, "engineer", "DATA_ENGINEER", "*", hash);
        insertUser(5, "steward", "DATA_STEWARD", "*", hash);
    }

    @Test
    void mineCatalogAndDefaultsSupportFiveRolesAndRequireAuthentication() throws Exception {
        mvc.perform(get("/api/permissions/mine")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mvc.perform(get("/api/permissions/catalog")).andExpect(status().isUnauthorized());

        String admin = login("admin");
        mvc.perform(get("/api/permissions/catalog").header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.roles[?(@=='DATA_ENGINEER')]").exists())
                .andExpect(jsonPath("$.data.resources[?(@=='hive')]").exists())
                .andExpect(jsonPath("$.data.resources[?(@=='governance')]").exists())
                .andExpect(jsonPath("$.data.resources[?(@=='clusters')]").exists());
        assertThat(PermissionCatalog.resources().size() * PermissionCatalog.actions().size()).isEqualTo(336);
        mvc.perform(get("/api/permissions/matrix").param("role", "DATA_STEWARD").header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("DATA_STEWARD"));
        mvc.perform(get("/api/permissions/catalog").header("Authorization", login("analyst")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/permissions/matrix").header("Authorization", login("viewer")))
                .andExpect(status().isForbidden());

        assertThat(policy(login("analyst"), "sql", "execute")).isTrue();
        assertThat(policy(login("analyst"), "users", "view")).isFalse();
        assertThat(policy(login("viewer"), "overview", "view")).isTrue();
        assertThat(policy(login("viewer"), "dashboards", "create")).isFalse();
        assertThat(policy(login("engineer"), "hive", "sync")).isTrue();
        assertThat(policy(login("engineer"), "governance", "delete")).isFalse();
        assertThat(policy(login("steward"), "governance", "evaluate")).isTrue();
        assertThat(policy(login("steward"), "sql", "execute")).isFalse();
        assertThat(policy(login("engineer"), "clusters", "sync")).isTrue();
        assertThat(policy(login("engineer"), "clusters", "manage")).isFalse();
        assertThat(policy(login("steward"), "clusters", "view")).isTrue();
    }

    @Test
    void grantRevokeAndResetTakeEffectOnTheVeryNextRequestAndAreAudited() throws Exception {
        String admin = login("admin");
        String viewer = login("viewer");
        String dashboard = "{\"name\":\"动态权限看板\",\"layoutJson\":\"{\\\"widgets\\\":[]}\",\"shared\":false}";

        mvc.perform(post("/api/dashboards").header("Authorization", viewer).contentType(MediaType.APPLICATION_JSON)
                .content(dashboard)).andExpect(status().isForbidden());
        updatePolicy(admin, "VIEWER", "dashboards", "create", true);
        mvc.perform(post("/api/dashboards").header("Authorization", viewer).contentType(MediaType.APPLICATION_JSON)
                .content(dashboard)).andExpect(status().isOk());
        updatePolicy(admin, "VIEWER", "dashboards", "create", false);
        mvc.perform(post("/api/dashboards").header("Authorization", viewer).contentType(MediaType.APPLICATION_JSON)
                .content(dashboard)).andExpect(status().isForbidden());

        updatePolicy(admin, "ANALYST", "users", "view", true);
        mvc.perform(get("/api/users").header("Authorization", login("analyst"))).andExpect(status().isOk());
        mvc.perform(post("/api/permissions/reset").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ANALYST\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("ANALYST"));
        mvc.perform(get("/api/users").header("Authorization", login("analyst"))).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM query_audit WHERE model_provider='PERMISSION'",
                Long.class)).isEqualTo(4);
    }

    @Test
    void administratorCannotBeLockedOutAndCustomManageGrantDoesNotElevate() throws Exception {
        String admin = login("admin");
        mvc.perform(put("/api/permissions/ADMIN/overview/view").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"allowed\":false}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/permissions/reset").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isBadRequest());

        jdbc.update("UPDATE role_policy SET allowed=FALSE WHERE role='ADMIN' AND resource='system' AND action='view'");
        mvc.perform(get("/api/system/demo-stats").header("Authorization", admin)).andExpect(status().isOk());

        updatePolicy(admin, "ANALYST", "permissions", "manage", true);
        String analyst = login("analyst");
        mvc.perform(get("/api/permissions/matrix").header("Authorization", analyst)).andExpect(status().isForbidden());
        mvc.perform(put("/api/permissions/VIEWER/overview/view").header("Authorization", analyst)
                .contentType(MediaType.APPLICATION_JSON).content("{\"allowed\":true}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void grantedMutationStillEnforcesObjectOwnership() throws Exception {
        String admin = login("admin");
        String viewer = login("viewer");
        updatePolicy(admin, "VIEWER", "dashboards", "delete", true);
        jdbc.update("INSERT INTO dashboard_config(user_id,name,layout_json,is_shared) VALUES(1,'ADMIN OWNED','{}',FALSE)");
        Long adminDashboard = jdbc.queryForObject("SELECT id FROM dashboard_config WHERE user_id=1", Long.class);

        mvc.perform(delete("/api/dashboards/{id}", adminDashboard).header("Authorization", viewer))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dashboard_config WHERE id=?", Long.class, adminDashboard))
                .isEqualTo(1);

        jdbc.update("INSERT INTO dashboard_config(user_id,name,layout_json,is_shared) VALUES(3,'VIEWER OWNED','{}',FALSE)");
        Long viewerDashboard = jdbc.queryForObject("SELECT id FROM dashboard_config WHERE user_id=3", Long.class);
        mvc.perform(delete("/api/dashboards/{id}", viewerDashboard).header("Authorization", viewer))
                .andExpect(status().isOk());

        jdbc.update("INSERT INTO chat_session(id,user_id,title) VALUES('00000000-0000-0000-0000-000000000001',1,'PRIVATE')");
        mvc.perform(get("/api/chat/sessions/{id}/messages", "00000000-0000-0000-0000-000000000001")
                .header("Authorization", viewer)).andExpect(status().isForbidden());
    }

    @Test
    void everyMappedApiViewAndMutationHasAServerSidePermission() {
        java.util.ArrayList<String> unmapped = new java.util.ArrayList<>();
        requestMappings.getHandlerMethods().forEach((mapping, method) -> {
            if (mapping.getPathPatternsCondition() == null) {
                return;
            }
            for (String path : mapping.getPathPatternsCondition().getPatternValues()) {
                if (!path.startsWith("/api/") || path.startsWith("/api/auth/") || "/api/system/health".equals(path)
                        || "/api/permissions/mine".equals(path)) {
                    continue;
                }
                for (RequestMethod httpMethod : mapping.getMethodsCondition().getMethods()) {
                    if (PermissionCatalog.endpoint(httpMethod.name(), path).isEmpty()) {
                        unmapped.add(httpMethod + " " + path);
                    }
                }
            }
        });
        assertThat(unmapped).as("every controller endpoint must have an explicit dynamic policy").isEmpty();
    }

    private void updatePolicy(String admin, String role, String resource, String action, boolean allowed) throws Exception {
        mvc.perform(put("/api/permissions/{role}/{resource}/{action}", role, resource, action)
                .header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("allowed", allowed))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.allowed").value(allowed));
    }

    private boolean policy(String bearer, String resource, String action) throws Exception {
        MvcResult result = mvc.perform(get("/api/permissions/mine").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn();
        JsonNode policies = objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("policies");
        for (JsonNode policy : policies) {
            if (resource.equals(policy.path("resource").asText()) && action.equals(policy.path("action").asText())) {
                return policy.path("allowed").asBoolean();
            }
        }
        throw new AssertionError("Policy not found: " + resource + "/" + action);
    }

    private String login(String username) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("username", username, "password", "Test@12345"))))
                .andExpect(status().isOk()).andReturn();
        String token = result.getResponse().getCookie("max_session").getValue();
        return "Bearer " + token;
    }

    private void insertUser(long id, String username, String role, String region, String passwordHash) {
        jdbc.update("INSERT INTO app_user(id,username,display_name,password_hash,role,region_scope,enabled) "
                + "VALUES(?,?,?,?,?,?,TRUE)", id, username, username, passwordHash, role, region);
    }

}
