/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.domain;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Domain ACL and document lifecycle. All callers, including non-MVC callers, pass through these checks. */
@Service
public class DomainService {

    private static final Set<String> ACCESS_LEVELS = Set.of("READ", "WRITE", "MANAGE");

    private final JdbcTemplate jdbc;

    public DomainService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PageResponse<DomainView> listDomains(int page, int size) {
        PageRequest request = PageRequest.of(page, size);
        CurrentUser user = AuthContext.current();
        String visibility = user.isAdmin() ? "" : " WHERE d.enabled=TRUE AND (d.code='GLOBAL' OR d.owner_id=? "
                + "OR EXISTS(SELECT 1 FROM domain_member m WHERE m.domain_id=d.id AND m.user_id=?))";
        Object[] arguments = user.isAdmin() ? new Object[0] : new Object[] { user.id(), user.id() };
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM domain_workspace d" + visibility, Long.class, arguments);
        String sql = domainSelect(user) + visibility + " ORDER BY d.code LIMIT ? OFFSET ?";
        List<Object> parameters = new ArrayList<>();
        if (!user.isAdmin()) {
            parameters.add(user.id());
            parameters.add(user.id());
            parameters.add(user.id());
        }
        parameters.add(request.size());
        parameters.add(request.offset());
        List<DomainView> items = jdbc.query(sql, this::domainRow, parameters.toArray());
        return PageResponse.of(items, request, total == null ? 0 : total);
    }

    @Transactional
    public DomainView createDomain(String rawCode, String name, String description, Boolean inheritGlobal) {
        CurrentUser user = AuthContext.requireAnalyst();
        String code = domainCode(rawCode);
        if ("GLOBAL".equals(code)) {
            throw ApiException.badRequest("GLOBAL 是系统保留域");
        }
        requireText(name, "域名称", 160);
        requireLength(description, "域说明", 2000);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO domain_workspace(code,name,description,"
                    + "owner_id,inherit_global) VALUES(?,?,?,?,?)", new String[] { "id" });
            ps.setString(1, code);
            ps.setString(2, name.strip());
            ps.setString(3, description);
            ps.setLong(4, user.id());
            ps.setBoolean(5, inheritGlobal == null || inheritGlobal);
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        jdbc.update("INSERT INTO domain_member(domain_id,user_id,access_level) VALUES(?,?,'MANAGE')", id, user.id());
        return requireDomainManage(code);
    }

    @Transactional
    public DomainView updateDomain(String rawCode, String name, String description, Boolean inheritGlobal,
            Boolean enabled) {
        AuthContext.requireAnalyst();
        DomainView current = requireDomainManage(rawCode);
        requireText(name, "域名称", 160);
        requireLength(description, "域说明", 2000);
        if ("GLOBAL".equals(current.code()) && (enabled != null && !enabled)) {
            throw ApiException.badRequest("GLOBAL 必须保持启用");
        }
        if ("GLOBAL".equals(current.code()) && inheritGlobal != null && inheritGlobal) {
            throw ApiException.badRequest("GLOBAL 不能继承自身");
        }
        jdbc.update("UPDATE domain_workspace SET name=?,description=?,inherit_global=?,enabled=?,updated_at=CURRENT_TIMESTAMP "
                + "WHERE id=?", name.strip(), description,
                inheritGlobal == null ? current.inheritGlobal() : inheritGlobal,
                enabled == null ? current.enabled() : enabled, current.id());
        return requireDomainManage(rawCode);
    }

    @Transactional
    public void deleteDomain(String rawCode) {
        DomainView domain = requireDomainManage(rawCode);
        if ("GLOBAL".equals(domain.code())) {
            throw ApiException.badRequest("GLOBAL 不能删除");
        }
        Long views = jdbc.queryForObject("SELECT COUNT(*) FROM semantic_view WHERE domain_code=?", Long.class,
                domain.code());
        if (views != null && views > 0) {
            throw ApiException.badRequest("请先删除该域的语义视图");
        }
        jdbc.update("DELETE FROM rag_message WHERE session_id IN (SELECT id FROM rag_session WHERE domain_id=?)",
                domain.id());
        jdbc.update("DELETE FROM rag_session WHERE domain_id=?", domain.id());
        jdbc.update("DELETE FROM rag_chunk WHERE domain_id=?", domain.id());
        jdbc.update("DELETE FROM domain_document WHERE domain_id=?", domain.id());
        jdbc.update("DELETE FROM domain_member WHERE domain_id=?", domain.id());
        jdbc.update("DELETE FROM domain_workspace WHERE id=?", domain.id());
    }

    public DomainView requireDomainRead(String rawCode) {
        return requireAccess(rawCode, "READ");
    }

    public DomainView requireDomainWrite(String rawCode) {
        return requireAccess(rawCode, "WRITE");
    }

    public DomainView requireDomainManage(String rawCode) {
        return requireAccess(rawCode, "MANAGE");
    }

    public List<String> accessibleDomainCodes() {
        CurrentUser user = AuthContext.current();
        if (user.isAdmin()) {
            return null;
        }
        return jdbc.queryForList("SELECT d.code FROM domain_workspace d WHERE d.enabled=TRUE AND "
                + "(d.code='GLOBAL' OR d.owner_id=? OR EXISTS(SELECT 1 FROM domain_member m "
                + "WHERE m.domain_id=d.id AND m.user_id=?)) ORDER BY d.code", String.class, user.id(), user.id());
    }

    public PageResponse<DocumentView> listDocuments(String rawCode, int page, int size) {
        DomainView domain = requireDomainRead(rawCode);
        PageRequest request = PageRequest.of(page, size);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM domain_document WHERE domain_id=?", Long.class,
                domain.id());
        List<DocumentView> items = jdbc.query(documentSelect() + " WHERE d.domain_id=? ORDER BY d.id DESC LIMIT ? OFFSET ?",
                this::documentRow, domain.id(), request.size(), request.offset());
        return PageResponse.of(items, request, total == null ? 0 : total);
    }

    @Transactional
    public DocumentView importDocument(String rawCode, String title, String content, String tags, String sourceName,
            String docType) {
        DomainView domain = requireDomainWrite(rawCode);
        validateDocument(title, content, tags, sourceName, docType);
        CurrentUser user = AuthContext.current();
        KeyHolder keys = new GeneratedKeyHolder();
        String checksum = LocalTextIndex.sha256(content);
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO domain_document(domain_id,title,doc_type,"
                    + "content,tags,source_name,checksum,status,created_by) VALUES(?,?,?,?,?,?,?,'INDEXING',?)",
                    new String[] { "id" });
            ps.setLong(1, domain.id());
            ps.setString(2, title.strip());
            ps.setString(3, normalizeDocType(docType));
            ps.setString(4, content);
            ps.setString(5, tags);
            ps.setString(6, sourceName);
            ps.setString(7, checksum);
            ps.setLong(8, user.id());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        replaceChunks(id, domain.id(), content);
        jdbc.update("UPDATE domain_document SET status='INDEXED',updated_at=CURRENT_TIMESTAMP WHERE id=?", id);
        return getDocument(id);
    }

    /** Atomically replaces only this document's chunks; a failure restores both text and old index. */
    @Transactional
    public DocumentView updateDocument(long id, String title, String content, String tags, String sourceName,
            String docType) {
        DocumentView previous = getDocument(id);
        DomainView domain = requireDomainWrite(previous.domainCode());
        validateDocument(title, content, tags, sourceName, docType);
        jdbc.update("UPDATE domain_document SET title=?,doc_type=?,content=?,tags=?,source_name=?,checksum=?,"
                + "status='INDEXING',updated_at=CURRENT_TIMESTAMP WHERE id=?", title.strip(), normalizeDocType(docType),
                content, tags, sourceName, LocalTextIndex.sha256(content), id);
        jdbc.update("DELETE FROM rag_chunk WHERE document_id=?", id);
        replaceChunks(id, domain.id(), content);
        jdbc.update("UPDATE domain_document SET status='INDEXED' WHERE id=?", id);
        return getDocument(id);
    }

    @Transactional
    public int deleteDocument(long id) {
        DocumentView document = getDocument(id);
        DomainView domain = requireDomainWrite(document.domainCode());
        int chunks = jdbc.update("DELETE FROM rag_chunk WHERE document_id=? AND domain_id=?", id, domain.id());
        jdbc.update("DELETE FROM domain_document WHERE id=? AND domain_id=?", id, domain.id());
        return chunks;
    }

    public DocumentView getDocument(long id) {
        List<DocumentView> documents = jdbc.query(documentSelect() + " WHERE d.id=?", this::documentRow, id);
        if (documents.isEmpty()) {
            throw ApiException.notFound("文档不存在");
        }
        requireDomainRead(documents.get(0).domainCode());
        return documents.get(0);
    }

    public List<DomainMemberView> listMembers(String rawCode) {
        DomainView domain = requireDomainRead(rawCode);
        return jdbc.query("SELECT m.user_id,u.username,u.display_name,m.access_level,m.created_at "
                + "FROM domain_member m JOIN app_user u ON u.id=m.user_id WHERE m.domain_id=? ORDER BY u.username",
                (rs, row) -> new DomainMemberView(rs.getLong("user_id"), rs.getString("username"),
                        rs.getString("display_name"), rs.getString("access_level"), time(rs.getTimestamp("created_at"))),
                domain.id());
    }

    @Transactional
    public DomainMemberView putMember(String rawCode, long userId, String rawAccessLevel) {
        DomainView domain = requireDomainManage(rawCode);
        String accessLevel = rawAccessLevel == null ? "READ" : rawAccessLevel.trim().toUpperCase(Locale.ROOT);
        if (!ACCESS_LEVELS.contains(accessLevel)) {
            throw ApiException.badRequest("成员权限仅支持 READ、WRITE、MANAGE");
        }
        Long users = jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE id=? AND enabled=TRUE", Long.class, userId);
        if (users == null || users == 0) {
            throw ApiException.notFound("用户不存在或已禁用");
        }
        if (jdbc.update("UPDATE domain_member SET access_level=? WHERE domain_id=? AND user_id=?", accessLevel,
                domain.id(), userId) == 0) {
            jdbc.update("INSERT INTO domain_member(domain_id,user_id,access_level) VALUES(?,?,?)", domain.id(), userId,
                    accessLevel);
        }
        return listMembers(rawCode).stream().filter(member -> member.userId() == userId).findFirst()
                .orElseThrow(() -> ApiException.notFound("成员保存失败"));
    }

    @Transactional
    public void deleteMember(String rawCode, long userId) {
        DomainView domain = requireDomainManage(rawCode);
        if (domain.ownerId() == userId) {
            throw ApiException.badRequest("不能移除域所有者");
        }
        if (jdbc.update("DELETE FROM domain_member WHERE domain_id=? AND user_id=?", domain.id(), userId) == 0) {
            throw ApiException.notFound("域成员不存在");
        }
    }

    private DomainView requireAccess(String rawCode, String required) {
        String code = domainCode(rawCode);
        CurrentUser user = AuthContext.current();
        List<DomainView> found = user.isAdmin()
                ? jdbc.query(domainSelect(user) + " WHERE d.code=?", this::domainRow, code)
                : jdbc.query(domainSelect(user) + " WHERE d.code=?", this::domainRow, user.id(), code);
        if (found.isEmpty()) {
            throw ApiException.notFound("数据域不存在");
        }
        DomainView domain = found.get(0);
        if (user.isAdmin()) {
            return domain;
        }
        if (!domain.enabled()) {
            throw ApiException.forbidden("数据域已停用");
        }
        String actual = domain.ownerId().equals(user.id()) ? "MANAGE" : domain.accessLevel();
        if (actual == null) {
            actual = "GLOBAL".equals(code) ? "READ" : "NONE";
        }
        if (rank(actual) < rank(required)) {
            throw ApiException.forbidden("当前用户没有该数据域的" + required + "权限");
        }
        return new DomainView(domain.id(), domain.code(), domain.name(), domain.description(), domain.ownerId(),
                domain.ownerName(), domain.inheritGlobal(), domain.enabled(), actual, domain.createdAt(),
                domain.updatedAt());
    }

    private String domainSelect(CurrentUser user) {
        String access = user.isAdmin() ? "'MANAGE'" : "COALESCE((SELECT m.access_level FROM domain_member m "
                + "WHERE m.domain_id=d.id AND m.user_id=?),CASE WHEN d.code='GLOBAL' THEN 'READ' ELSE 'NONE' END)";
        return "SELECT d.id,d.code,d.name,d.description,d.owner_id,u.username AS owner_name,d.inherit_global,"
                + "d.enabled," + access + " AS access_level,d.created_at,d.updated_at FROM domain_workspace d "
                + "JOIN app_user u ON u.id=d.owner_id";
    }

    private DomainView domainRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new DomainView(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("description"),
                rs.getLong("owner_id"), rs.getString("owner_name"), rs.getBoolean("inherit_global"),
                rs.getBoolean("enabled"), rs.getString("access_level"), time(rs.getTimestamp("created_at")),
                time(rs.getTimestamp("updated_at")));
    }

    private String documentSelect() {
        return "SELECT d.id,w.code AS domain_code,d.title,d.doc_type,d.content,d.tags,d.source_name,d.checksum,"
                + "d.status,d.created_by,d.created_at,d.updated_at,(SELECT COUNT(*) FROM rag_chunk c "
                + "WHERE c.document_id=d.id) AS chunk_count FROM domain_document d "
                + "JOIN domain_workspace w ON w.id=d.domain_id";
    }

    private DocumentView documentRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new DocumentView(rs.getLong("id"), rs.getString("domain_code"), rs.getString("title"),
                rs.getString("doc_type"), rs.getString("content"), rs.getString("tags"), rs.getString("source_name"),
                rs.getString("checksum"), rs.getString("status"), rs.getLong("created_by"),
                time(rs.getTimestamp("created_at")), time(rs.getTimestamp("updated_at")), rs.getInt("chunk_count"));
    }

    private void replaceChunks(long documentId, long domainId, String content) {
        List<LocalTextIndex.Chunk> chunks = LocalTextIndex.chunks(content);
        List<Object[]> rows = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            LocalTextIndex.Chunk chunk = chunks.get(i);
            rows.add(new Object[] { documentId, domainId, i, chunk.content(), chunk.contentHash(), chunk.vectorJson(),
                    chunk.tokenCount() });
        }
        jdbc.batchUpdate("INSERT INTO rag_chunk(document_id,domain_id,chunk_index,content,content_hash,vector_json,"
                + "token_count) VALUES(?,?,?,?,?,?,?)", rows);
    }

    private void validateDocument(String title, String content, String tags, String sourceName, String docType) {
        requireText(title, "文档标题", 200);
        requireText(content, "文档内容", 200_000);
        requireLength(tags, "标签", 1000);
        requireLength(sourceName, "来源名称", 500);
        normalizeDocType(docType);
        if (LocalTextIndex.chunks(content).isEmpty()) {
            throw ApiException.badRequest("文档没有可索引的文本");
        }
    }

    private static String normalizeDocType(String docType) {
        String value = docType == null || docType.isBlank() ? "TEXT" : docType.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("TEXT", "MARKDOWN").contains(value)) {
            throw ApiException.badRequest("文档类型仅支持 TEXT 或 MARKDOWN");
        }
        return value;
    }

    public static String domainCode(String value) {
        if (value == null) {
            throw ApiException.badRequest("域编码不能为空");
        }
        String code = value.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z][A-Z0-9_]{0,39}")) {
            throw ApiException.badRequest("域编码须以字母开头，仅含字母、数字、下划线，最多 40 字符");
        }
        return code;
    }

    private static int rank(String access) {
        return switch (access) {
            case "MANAGE" -> 3;
            case "WRITE" -> 2;
            case "READ" -> 1;
            default -> 0;
        };
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private static void requireText(String value, String label, int max) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw ApiException.badRequest(label + "不能为空且最多 " + max + " 字符");
        }
    }

    private static void requireLength(String value, String label, int max) {
        if (value != null && value.length() > max) {
            throw ApiException.badRequest(label + "最多 " + max + " 字符");
        }
    }

    public record DomainView(Long id, String code, String name, String description, Long ownerId, String ownerName,
            Boolean inheritGlobal, Boolean enabled, String accessLevel, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record DocumentView(Long id, String domainCode, String title, String docType, String content, String tags,
            String sourceName, String checksum, String status, Long createdBy, LocalDateTime createdAt,
            LocalDateTime updatedAt, int chunkCount) {
    }

    public record DomainMemberView(Long userId, String username, String displayName, String accessLevel,
            LocalDateTime createdAt) {
    }
}
