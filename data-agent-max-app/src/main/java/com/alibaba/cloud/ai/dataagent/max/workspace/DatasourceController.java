/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.ai.SecretCipher;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveJdbcUrlValidator;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveService;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/datasources")
public class DatasourceController {

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final HiveService hive;

    public DatasourceController(JdbcTemplate jdbc, SecretCipher cipher, HiveService hive) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.hive = hive;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        AuthContext.requireAdmin();
        return ApiResponse.ok(jdbc.queryForList(select() + " ORDER BY id"));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody DatasourceRequest request) {
        AuthContext.requireAdmin();
        validateUrl(request.dbType(), request.jdbcUrl());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO datasource_config(name,db_type,jdbc_url,"
                    + "username,password_secret,enabled) VALUES(?,?,?,?,?,TRUE)", new String[] { "id" });
            ps.setString(1, request.name());
            ps.setString(2, request.dbType());
            ps.setString(3, request.jdbcUrl());
            ps.setString(4, request.username());
            ps.setString(5, cipher.encrypt(request.password()));
            return ps;
        }, keys);
        return ApiResponse.ok(jdbc.queryForMap(select() + " WHERE id=?", keys.getKey().longValue()));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<Map<String, Object>> test(@PathVariable long id) {
        AuthContext.requireAdmin();
        Map<String, Object> ds = jdbc.queryForMap("SELECT * FROM datasource_config WHERE id=?", id);
        if ("HIVE".equals(ds.get("db_type"))) {
            return ApiResponse.ok(hive.testConnection(id).asMap());
        }
        long started = System.nanoTime();
        String status = "SUCCESS";
        String message;
        try (var connection = DriverManager.getConnection(ds.get("jdbc_url").toString(),
                ds.get("username") == null ? "" : ds.get("username").toString(),
                ds.get("password_secret") == null ? "" : cipher.decrypt((String) ds.get("password_secret")))) {
            connection.setReadOnly(true);
            boolean valid = connection.isValid(5);
            if (!valid) {
                throw new IllegalStateException("连接未通过有效性检查");
            }
            message = connection.getMetaData().getDatabaseProductName() + " · "
                    + connection.getMetaData().getDatabaseProductVersion() + " · 只读连接正常";
        }
        catch (Exception ex) {
            status = "FAILED";
            message = friendly(ex);
        }
        long latency = (System.nanoTime() - started) / 1_000_000;
        jdbc.update("UPDATE datasource_config SET last_test_status=?,last_test_message=?,last_tested_at=CURRENT_TIMESTAMP "
                + "WHERE id=?", status, message, id);
        final boolean success = status.equals("SUCCESS");
        return ApiResponse.ok(Map.of("success", success, "message", message, "latencyMs", latency));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        AuthContext.requireAdmin();
        Long builtIn = jdbc.queryForObject("SELECT MIN(id) FROM datasource_config", Long.class);
        if (builtIn != null && builtIn == id) {
            throw ApiException.badRequest("内置演示数仓受保护，不能删除");
        }
        if (jdbc.update("DELETE FROM datasource_config WHERE id=?", id) == 0) {
            throw ApiException.notFound("数据源不存在");
        }
        return ApiResponse.ok(Map.of("deleted", true));
    }

    private void validateUrl(String type, String url) {
        String prefix = switch (type) {
            case "H2" -> "jdbc:h2:";
            case "MYSQL" -> "jdbc:mysql:";
            case "POSTGRESQL" -> "jdbc:postgresql:";
            case "HIVE" -> "jdbc:hive2://";
            default -> throw ApiException.badRequest("当前版本支持 H2、MySQL、PostgreSQL、HiveServer2 连接");
        };
        if (!url.startsWith(prefix) || url.matches("(?i).*(?:password|pwd)=.*")) {
            throw ApiException.badRequest("JDBC URL 与数据库类型不匹配，且密码必须放在加密密码字段中");
        }
        if (url.matches("(?i).*(?:\\bINIT\\s*=|RUNSCRIPT|CREATE\\s+ALIAS|allowMultiQueries\\s*=\\s*true).*")) {
            throw ApiException.badRequest("JDBC URL 包含禁止的初始化、脚本、别名或多语句参数");
        }
        if ("HIVE".equals(type)) {
            HiveJdbcUrlValidator.validate(url);
        }
    }

    private String friendly(Exception ex) {
        String text = ex.getMessage() == null ? "连接失败" : ex.getMessage();
        text = text.replaceAll("(?i)(password|pwd)=[^;\\s]+", "$1=******");
        return "连接失败：" + text.substring(0, Math.min(400, text.length()));
    }

    private String select() {
        return "SELECT id,name,db_type AS \"dbType\",jdbc_url AS \"jdbcUrl\",username,enabled,"
                + "last_test_status AS \"lastTestStatus\",last_test_message AS \"lastTestMessage\","
                + "last_tested_at AS \"lastTestedAt\",created_at AS \"createdAt\","
                + "CASE WHEN id=(SELECT MIN(id) FROM datasource_config) THEN TRUE ELSE FALSE END AS \"builtIn\" "
                + "FROM datasource_config";
    }

    public record DatasourceRequest(@NotBlank @Size(max = 100) String name,
            @NotBlank @Pattern(regexp = "H2|MYSQL|POSTGRESQL|HIVE") String dbType,
            @NotBlank @Size(max = 1000) String jdbcUrl,
            @Size(max = 120) String username, @Size(max = 500) String password) {
    }
}
