package com.alibaba.cloud.ai.dataagent.max.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
class AuthRepository {

    private final JdbcClient jdbc;

    AuthRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<UserRecord> findByUsername(String username) {
        return jdbc.sql("""
                        SELECT id, username, display_name, password_hash, role, region_scope, enabled, created_at
                        FROM app_user WHERE username = ?
                        """)
                .param(username)
                .query(AuthRepository::mapUser)
                .optional();
    }

    Optional<UserRecord> findById(long id) {
        return jdbc.sql("""
                        SELECT id, username, display_name, password_hash, role, region_scope, enabled, created_at
                        FROM app_user WHERE id = ?
                        """)
                .param(id)
                .query(AuthRepository::mapUser)
                .optional();
    }

    List<UserRecord> findAll() {
        return jdbc.sql("""
                        SELECT id, username, display_name, password_hash, role, region_scope, enabled, created_at
                        FROM app_user ORDER BY id
                        """)
                .query(AuthRepository::mapUser)
                .list();
    }

    UserRecord insert(String username, String displayName, String passwordHash, String role, String regionScope,
            boolean enabled) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO app_user(username, display_name, password_hash, role, region_scope, enabled)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .params(username, displayName, passwordHash, role, regionScope, enabled)
                .update(keys, "id");
        return findById(keys.getKey().longValue()).orElseThrow();
    }

    void update(long id, String displayName, String passwordHash, String role, String regionScope, boolean enabled) {
        jdbc.sql("""
                        UPDATE app_user SET display_name = ?, password_hash = ?, role = ?, region_scope = ?,
                        enabled = ? WHERE id = ?
                        """)
                .params(displayName, passwordHash, role, regionScope, enabled, id)
                .update();
    }

    void deleteUser(long id) {
        jdbc.sql("DELETE FROM app_user WHERE id = ?").param(id).update();
    }

    void insertSession(String tokenHash, long userId, String csrfToken, Instant expiresAt) {
        jdbc.sql("""
                        INSERT INTO auth_session(token_hash, user_id, csrf_token, expires_at)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(tokenHash, userId, csrfToken, Timestamp.from(expiresAt))
                .update();
    }

    Optional<SessionRecord> findValidSession(String tokenHash, Instant now) {
        return jdbc.sql("""
                        SELECT u.id, u.username, u.display_name, u.role, u.region_scope,
                               s.csrf_token, s.expires_at
                        FROM auth_session s JOIN app_user u ON u.id = s.user_id
                        WHERE s.token_hash = ? AND s.expires_at > ? AND u.enabled = TRUE
                        """)
                .params(tokenHash, Timestamp.from(now))
                .query(AuthRepository::mapSession)
                .optional();
    }

    void deleteSession(String tokenHash) {
        jdbc.sql("DELETE FROM auth_session WHERE token_hash = ?").param(tokenHash).update();
    }

    void deleteSessionsForUser(long userId) {
        jdbc.sql("DELETE FROM auth_session WHERE user_id = ?").param(userId).update();
    }

    int deleteExpiredSessions(Instant now) {
        return jdbc.sql("DELETE FROM auth_session WHERE expires_at <= ?")
                .param(Timestamp.from(now))
                .update();
    }

    private static UserRecord mapUser(ResultSet rs, int rowNumber) throws SQLException {
        return new UserRecord(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
                rs.getString("password_hash"), rs.getString("role"), rs.getString("region_scope"),
                rs.getBoolean("enabled"), rs.getTimestamp("created_at").toInstant());
    }

    private static SessionRecord mapSession(ResultSet rs, int rowNumber) throws SQLException {
        CurrentUser user = new CurrentUser(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
                rs.getString("role"), rs.getString("region_scope"));
        return new SessionRecord(user, rs.getString("csrf_token"), rs.getTimestamp("expires_at").toInstant());
    }

    record UserRecord(long id, String username, String displayName, String passwordHash, String role,
            String regionScope, boolean enabled, Instant createdAt) {

        CurrentUser currentUser() {
            return new CurrentUser(id, username, displayName, role, regionScope);
        }

    }

    record SessionRecord(CurrentUser user, String csrfToken, Instant expiresAt) {
    }

}
