/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.assets;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.assets.AssetHealthService.HealthInput;
import com.alibaba.cloud.ai.dataagent.max.assets.AssetHealthService.HealthScore;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.alibaba.cloud.ai.dataagent.max.domain.DomainService;
import com.alibaba.cloud.ai.dataagent.max.hive.HiveMetadata;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Unified local asset catalog, 360 evidence, governance workflow and object-level ACL. */
@Service
public class AssetService {

    public static final String HIVE_TABLE = "HIVE_TABLE";

    public static final String LOCAL_TABLE = "LOCAL_TABLE";

    public static final String SEMANTIC_VIEW = "SEMANTIC_VIEW";

    private static final Set<String> ASSET_TYPES = Set.of(HIVE_TABLE, LOCAL_TABLE, SEMANTIC_VIEW);

    private static final Set<String> CERTIFICATIONS = Set.of("UNCERTIFIED", "IN_REVIEW", "CERTIFIED", "REJECTED");

    private static final Set<String> ISSUE_STATUSES = Set.of("OPEN", "IN_PROGRESS", "RESOLVED", "VERIFIED", "CLOSED");

    private static final Set<String> SEVERITIES = Set.of("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL");

    private static final Set<String> REVIEW_STATUSES = Set.of("PENDING", "IN_REVIEW", "APPROVED", "REJECTED");

    private static final Map<String, Set<String>> STATUS_TRANSITIONS = Map.of(
            "OPEN", Set.of("IN_PROGRESS", "RESOLVED"),
            "IN_PROGRESS", Set.of("OPEN", "RESOLVED"),
            "RESOLVED", Set.of("IN_PROGRESS", "VERIFIED"),
            "VERIFIED", Set.of("RESOLVED", "CLOSED"),
            "CLOSED", Set.of());

    private static final Map<String, String> LOCAL_TABLES = localTables();

    private static final String ASSET_SELECT = "SELECT a.id,a.asset_type,a.source_id,a.asset_key,a.name,a.database_name,"
            + "a.domain_code,a.owner,a.description,a.tags,a.certification,a.health_score,a.quality_score,a.metadata_json,"
            + "a.created_at,a.updated_at FROM asset_record a ";

    private static final String ISSUE_SELECT = "SELECT i.id,i.asset_id,a.asset_type,a.name AS asset_name,i.title,"
            + "i.description,i.severity,i.status,i.assignee_id,i.due_at,i.created_by,i.created_at,i.updated_at "
            + "FROM asset_issue i JOIN asset_record a ON a.id=i.asset_id ";

    private static final RowMapper<StoredAsset> ASSET_MAPPER = AssetService::mapAsset;

    private static final RowMapper<StoredIssue> ISSUE_MAPPER = AssetService::mapIssue;

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final DomainService domains;

    private final AssetHealthService healthService;

    public AssetService(JdbcTemplate jdbc, ObjectMapper objectMapper, DomainService domains,
            AssetHealthService healthService) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.domains = domains;
        this.healthService = healthService;
    }

    /**
     * Synchronizes already persisted source metadata only. This method never claims a remote Hive JDBC sync.
     * Human-owned owner/domain/tags/certification and the first stored description are intentionally not updated.
     */
    @Transactional
    public SyncResult sync() {
        AuthContext.find().ifPresent(user -> {
            if (!user.isAdmin() && !Set.of("DATA_ENGINEER", "DATA_STEWARD").contains(user.role())) {
                throw ApiException.forbidden("只有 ADMIN、DATA_ENGINEER 或 DATA_STEWARD 可以同步资产目录");
            }
        });
        long started = System.nanoTime();
        List<SourceAsset> sources = new ArrayList<>();
        sources.addAll(hiveSources());
        sources.addAll(localSources());
        sources.addAll(semanticSources());
        int hive = 0;
        int local = 0;
        int semantic = 0;
        int created = 0;
        int refreshed = 0;
        for (SourceAsset source : sources) {
            if (upsert(source)) {
                created++;
            }
            else {
                refreshed++;
            }
            switch (source.assetType()) {
                case HIVE_TABLE -> hive++;
                case LOCAL_TABLE -> local++;
                case SEMANTIC_VIEW -> semantic++;
                default -> throw new IllegalStateException("未知资产类型: " + source.assetType());
            }
        }
        for (SourceAsset source : sources) {
            StoredAsset stored = loadByKey(source.assetKey());
            refreshHealth(stored.id());
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM asset_record", Long.class);
        return new SyncResult(hive, local, semantic, created, refreshed, total == null ? 0 : total,
                LocalDateTime.now(), (System.nanoTime() - started) / 1_000_000,
                List.of("已持久化的 Hive 元数据快照", "本地业务表 JDBC 元数据（未读取业务行）", "本地语义视图定义"));
    }

    public PageResponse<AssetSummary> list(String query, String rawAssetType, String rawDomainCode,
            String rawCertification, String owner, Double minHealth, Double maxHealth, Integer page, Integer size) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        appendAccessibility(where, args, "a", user);
        appendFilters(where, args, query, rawAssetType, rawDomainCode, rawCertification, owner, minHealth, maxHealth);
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM asset_record a" + where, Long.class, args.toArray());
        long total = counted == null ? 0 : counted;
        List<AssetSummary> items = List.of();
        if (request.offset() < total) {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(request.size());
            pageArgs.add(request.offset());
            items = jdbc.query(ASSET_SELECT + where + " ORDER BY a.updated_at DESC,a.id DESC LIMIT ? OFFSET ?",
                    ASSET_MAPPER, pageArgs.toArray()).stream().map(this::summary).toList();
        }
        return PageResponse.of(items, request, total);
    }

    public AssetOverview overview() {
        CurrentUser user = AuthContext.current();
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        appendAccessibility(where, args, "a", user);
        List<StoredAsset> assets = jdbc.query(ASSET_SELECT + where + " ORDER BY a.id", ASSET_MAPPER, args.toArray());
        Map<String, Long> byType = new LinkedHashMap<>();
        Map<String, Long> byDomain = new LinkedHashMap<>();
        Map<String, Long> byCertification = new LinkedHashMap<>();
        long certified = 0;
        long errors = 0;
        double healthTotal = 0;
        for (StoredAsset asset : assets) {
            byType.merge(asset.assetType(), 1L, Long::sum);
            byDomain.merge(displayDomain(asset.domainCode()), 1L, Long::sum);
            byCertification.merge(asset.certification(), 1L, Long::sum);
            if ("CERTIFIED".equals(asset.certification())) {
                certified++;
            }
            Evaluation evaluation = evaluate(asset);
            healthTotal += evaluation.health().score();
            if (evaluation.quality().errorRules() > 0) {
                errors++;
            }
        }
        Long openIssues = jdbc.queryForObject("SELECT COUNT(*) FROM asset_issue i JOIN asset_record a ON a.id=i.asset_id "
                + where + " AND i.status IN ('OPEN','IN_PROGRESS')", Long.class, args.toArray());
        double average = assets.isEmpty() ? 0 : Math.round(healthTotal * 100.0 / assets.size()) / 100.0;
        return new AssetOverview(assets.size(), certified, average, openIssues == null ? 0 : openIssues, errors,
                byType, byDomain, byCertification);
    }

    public AssetDetail detail(String rawAssetType, long id) {
        StoredAsset asset = loadAsset(rawAssetType, id);
        requireRead(asset);
        Map<String, Object> metadata = readMetadata(asset.metadataJson());
        Evaluation evaluation = evaluate(asset);
        List<ReviewView> reviews = jdbc.query("SELECT id,asset_id,reviewer_id,status,comment,created_at "
                + "FROM asset_review WHERE asset_id=? ORDER BY id DESC LIMIT 100", this::reviewRow, asset.id());
        boolean subscribed = count("SELECT COUNT(*) FROM asset_subscription WHERE asset_id=? AND user_id=?",
                asset.id(), AuthContext.current().id()) > 0;
        return new AssetDetail(summary(asset, evaluation), metadata, columns(asset), evaluation.quality(), lineage(asset),
                evaluation.health(), evaluation.issues(), reviews, subscribed);
    }

    @Transactional
    public AssetSummary updateMetadata(String rawAssetType, long id, MetadataCommand command) {
        if (command == null) {
            throw ApiException.badRequest("资产元数据请求不能为空");
        }
        StoredAsset asset = loadAsset(rawAssetType, id);
        CurrentUser user = AuthContext.current();
        requireManage(asset, user);
        String owner = blankToNull(bounded(command.owner(), "owner", 120));
        String tags = bounded(command.tags(), "tags", 1000);
        String certification = command.certification() == null ? "UNCERTIFIED"
                : command.certification().trim().toUpperCase(Locale.ROOT);
        if (!CERTIFICATIONS.contains(certification)) {
            throw ApiException.badRequest("certification 仅允许 UNCERTIFIED、IN_REVIEW、CERTIFIED、REJECTED");
        }
        String domain = blankToNull(command.domainCode());
        if (domain != null) {
            domain = DomainService.domainCode(domain);
            if (!domain.equals(asset.domainCode()) && !user.isAdmin()) {
                domains.requireDomainManage(domain);
            }
            else if (user.isAdmin()) {
                domains.requireDomainRead(domain);
            }
        }
        String description = command.description() == null ? asset.description()
                : bounded(command.description(), "description", 2000);
        jdbc.update("UPDATE asset_record SET owner=?,domain_code=?,tags=?,certification=?,description=?,"
                + "updated_at=CURRENT_TIMESTAMP WHERE id=?", owner, domain, tags, certification, description, asset.id());
        refreshHealth(asset.id());
        return summary(loadById(asset.id()));
    }

    public PageResponse<IssueView> issues(Long assetId, String rawStatus, String rawSeverity, Long assigneeId,
            String query, Integer page, Integer size) {
        CurrentUser user = AuthContext.current();
        PageRequest request = PageRequest.of(page, size);
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        appendAccessibility(where, args, "a", user);
        if (assetId != null) {
            if (assetId <= 0) {
                throw ApiException.badRequest("assetId 必须为正数");
            }
            where.append("AND i.asset_id=? ");
            args.add(assetId);
        }
        if (rawStatus != null && !rawStatus.isBlank()) {
            String status = rawStatus.trim().toUpperCase(Locale.ROOT);
            if (!ISSUE_STATUSES.contains(status)) {
                throw ApiException.badRequest("未知问题状态: " + status);
            }
            where.append("AND i.status=? ");
            args.add(status);
        }
        if (rawSeverity != null && !rawSeverity.isBlank()) {
            String severity = severity(rawSeverity);
            where.append("AND i.severity=? ");
            args.add(severity);
        }
        if (assigneeId != null) {
            where.append("AND i.assignee_id=? ");
            args.add(assigneeId);
        }
        if (query != null && !query.isBlank()) {
            String checked = bounded(query.trim(), "q", 100);
            String like = "%" + escapeLike(checked.toLowerCase(Locale.ROOT)) + "%";
            where.append("AND (LOWER(i.title) LIKE ? ESCAPE '\\' OR LOWER(i.description) LIKE ? ESCAPE '\\' "
                    + "OR LOWER(a.name) LIKE ? ESCAPE '\\') ");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM asset_issue i JOIN asset_record a ON a.id=i.asset_id"
                + where, Long.class, args.toArray());
        long total = counted == null ? 0 : counted;
        List<IssueView> items = List.of();
        if (request.offset() < total) {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(request.size());
            pageArgs.add(request.offset());
            items = jdbc.query(ISSUE_SELECT + where + " ORDER BY i.updated_at DESC,i.id DESC LIMIT ? OFFSET ?",
                    ISSUE_MAPPER, pageArgs.toArray()).stream().map(this::issueView).toList();
        }
        return PageResponse.of(items, request, total);
    }

    @Transactional
    public IssueView createIssue(IssueCommand command) {
        if (command == null || command.assetId() == null || command.assetId() <= 0) {
            throw ApiException.badRequest("问题必须关联有效 assetId");
        }
        StoredAsset asset = loadById(command.assetId());
        requireWrite(asset, AuthContext.current());
        String title = required(command.title(), "title", 200);
        String description = bounded(command.description(), "description", 2000);
        String severity = severity(command.severity());
        Long assignee = validAssignee(command.assigneeId());
        CurrentUser user = AuthContext.current();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO asset_issue(asset_id,title,description,"
                    + "severity,status,assignee_id,due_at,created_by) VALUES(?,?,?,?,'OPEN',?,?,?)",
                    new String[] { "id" });
            ps.setLong(1, asset.id());
            ps.setString(2, title);
            ps.setString(3, description);
            ps.setString(4, severity);
            setNullableLong(ps, 5, assignee);
            setNullableTime(ps, 6, command.dueAt());
            ps.setLong(7, user.id());
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        event(id, "CREATED", "问题创建，初始状态 OPEN", user.id());
        refreshHealth(asset.id());
        return issueView(loadIssue(id));
    }

    @Transactional
    public IssueView updateIssue(long id, IssueUpdateCommand command) {
        if (command == null) {
            throw ApiException.badRequest("问题更新请求不能为空");
        }
        StoredIssue previous = loadIssue(id);
        StoredAsset asset = loadById(previous.assetId());
        CurrentUser user = AuthContext.current();
        if (!user.id().equals(previous.assigneeId())) {
            requireWrite(asset, user);
        }
        else {
            requireRead(asset);
        }
        jdbc.queryForObject("SELECT id FROM asset_issue WHERE id=? FOR UPDATE", Long.class, id);
        String title = command.title() == null ? previous.title() : required(command.title(), "title", 200);
        String description = command.description() == null ? previous.description()
                : bounded(command.description(), "description", 2000);
        String severity = command.severity() == null ? previous.severity() : severity(command.severity());
        String status = command.status() == null ? previous.status() : issueStatus(command.status());
        checkTransition(previous.status(), status);
        Long assignee = Boolean.TRUE.equals(command.clearAssignee()) ? null
                : command.assigneeId() == null ? previous.assigneeId() : validAssignee(command.assigneeId());
        LocalDateTime dueAt = Boolean.TRUE.equals(command.clearDueAt()) ? null
                : command.dueAt() == null ? previous.dueAt() : command.dueAt();
        jdbc.update("UPDATE asset_issue SET title=?,description=?,severity=?,status=?,assignee_id=?,due_at=?,"
                + "updated_at=CURRENT_TIMESTAMP WHERE id=?", title, description, severity, status, assignee, dueAt, id);
        List<String> changed = new ArrayList<>();
        if (!title.equals(previous.title()) || !java.util.Objects.equals(description, previous.description())
                || !severity.equals(previous.severity()) || !java.util.Objects.equals(assignee, previous.assigneeId())
                || !java.util.Objects.equals(dueAt, previous.dueAt())) {
            changed.add("字段");
        }
        if (!changed.isEmpty()) {
            event(id, "UPDATED", "更新问题字段：" + String.join(",", changed), user.id());
        }
        if (!status.equals(previous.status())) {
            event(id, "STATUS_CHANGED", previous.status() + " -> " + status, user.id());
        }
        refreshHealth(asset.id());
        return issueView(loadIssue(id));
    }

    @Transactional
    public IssueEventView addIssueEvent(long issueId, IssueEventCommand command) {
        if (command == null) {
            throw ApiException.badRequest("问题事件请求不能为空");
        }
        StoredIssue issue = loadIssue(issueId);
        StoredAsset asset = loadById(issue.assetId());
        CurrentUser user = AuthContext.current();
        if (!user.id().equals(issue.assigneeId())) {
            requireWrite(asset, user);
        }
        else {
            requireRead(asset);
        }
        String comment = bounded(command.comment(), "comment", 2000);
        String eventType = command.eventType() == null || command.eventType().isBlank() ? "COMMENT"
                : command.eventType().trim().toUpperCase(Locale.ROOT);
        if (!eventType.matches("[A-Z][A-Z0-9_]{0,39}")) {
            throw ApiException.badRequest("eventType 仅允许字母、数字、下划线，最多 40 字符");
        }
        String eventComment = comment;
        if (command.status() != null && !command.status().isBlank()) {
            String status = issueStatus(command.status());
            checkTransition(issue.status(), status);
            if (!status.equals(issue.status())) {
                jdbc.update("UPDATE asset_issue SET status=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", status, issueId);
                eventComment = (comment == null || comment.isBlank() ? "" : comment + "；")
                        + issue.status() + " -> " + status;
                if ("COMMENT".equals(eventType)) {
                    eventType = "STATUS_CHANGED";
                }
            }
        }
        long id = event(issueId, eventType, eventComment, user.id());
        refreshHealth(asset.id());
        return jdbc.query("SELECT id,issue_id,event_type,comment,actor_id,created_at FROM asset_issue_event WHERE id=?",
                this::eventRow, id).get(0);
    }

    public PageResponse<ReviewView> reviews(String rawAssetType, long assetId, Integer page, Integer size) {
        StoredAsset asset = loadAsset(rawAssetType, assetId);
        requireRead(asset);
        PageRequest request = PageRequest.of(page, size);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM asset_review WHERE asset_id=?", Long.class, asset.id());
        long counted = total == null ? 0 : total;
        List<ReviewView> items = List.of();
        if (request.offset() < counted) {
            items = jdbc.query("SELECT id,asset_id,reviewer_id,status,comment,created_at FROM asset_review "
                    + "WHERE asset_id=? ORDER BY id DESC LIMIT ? OFFSET ?", this::reviewRow, asset.id(), request.size(),
                    request.offset());
        }
        return PageResponse.of(items, request, counted);
    }

    @Transactional
    public ReviewView createReview(String rawAssetType, long assetId, ReviewCommand command) {
        if (command == null) {
            throw ApiException.badRequest("review 请求不能为空");
        }
        StoredAsset asset = loadAsset(rawAssetType, assetId);
        String status = command.status() == null ? "PENDING" : command.status().trim().toUpperCase(Locale.ROOT);
        if (!REVIEW_STATUSES.contains(status)) {
            throw ApiException.badRequest("review status 仅允许 PENDING、IN_REVIEW、APPROVED、REJECTED");
        }
        if ("APPROVED".equals(status) || "REJECTED".equals(status)) {
            requireManage(asset, AuthContext.current());
        }
        else {
            requireWrite(asset, AuthContext.current());
        }
        String comment = bounded(command.comment(), "comment", 2000);
        CurrentUser user = AuthContext.current();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO asset_review(asset_id,reviewer_id,status,"
                    + "comment) VALUES(?,?,?,?)", new String[] { "id" });
            ps.setLong(1, asset.id());
            ps.setLong(2, user.id());
            ps.setString(3, status);
            ps.setString(4, comment);
            return ps;
        }, keys);
        String certification = switch (status) {
            case "APPROVED" -> "CERTIFIED";
            case "REJECTED" -> "REJECTED";
            default -> "IN_REVIEW";
        };
        jdbc.update("UPDATE asset_record SET certification=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", certification,
                asset.id());
        refreshHealth(asset.id());
        long id = keys.getKey().longValue();
        return jdbc.query("SELECT id,asset_id,reviewer_id,status,comment,created_at FROM asset_review WHERE id=?",
                this::reviewRow, id).get(0);
    }

    @Transactional
    public SubscriptionView subscribe(String rawAssetType, long assetId) {
        StoredAsset asset = loadAsset(rawAssetType, assetId);
        requireRead(asset);
        long userId = AuthContext.current().id();
        jdbc.update("INSERT INTO asset_subscription(asset_id,user_id) SELECT ?,? WHERE NOT EXISTS "
                + "(SELECT 1 FROM asset_subscription WHERE asset_id=? AND user_id=?)", asset.id(), userId, asset.id(), userId);
        return new SubscriptionView(asset.id(), userId, true);
    }

    @Transactional
    public SubscriptionView unsubscribe(String rawAssetType, long assetId) {
        StoredAsset asset = loadAsset(rawAssetType, assetId);
        requireRead(asset);
        long userId = AuthContext.current().id();
        jdbc.update("DELETE FROM asset_subscription WHERE asset_id=? AND user_id=?", asset.id(), userId);
        return new SubscriptionView(asset.id(), userId, false);
    }

    private List<SourceAsset> hiveSources() {
        return jdbc.query("SELECT h.datasource_id,h.database_name,h.table_name,h.table_type,h.description,h.owner,"
                + "h.location,h.input_format,h.output_format,h.serde_lib,h.partition_columns,h.columns_json,h.row_count,"
                + "h.size_bytes,h.quality_score,h.tags,h.last_synced_at,d.name AS datasource_name,d.jdbc_url "
                + "FROM hive_table_asset h JOIN datasource_config d ON d.id=h.datasource_id AND d.db_type='HIVE' "
                + "ORDER BY h.datasource_id,h.database_name,h.table_name", (rs, rowNum) -> {
                    long datasourceId = rs.getLong("datasource_id");
                    String database = rs.getString("database_name");
                    String table = rs.getString("table_name");
                    Map<String, Object> metadata = new LinkedHashMap<>();
                    metadata.put("source", "HIVE_METADATA_SNAPSHOT");
                    metadata.put("datasourceId", datasourceId);
                    metadata.put("datasourceName", rs.getString("datasource_name"));
                    metadata.put("tableType", rs.getString("table_type"));
                    metadata.put("location", rs.getString("location"));
                    metadata.put("inputFormat", rs.getString("input_format"));
                    metadata.put("outputFormat", rs.getString("output_format"));
                    metadata.put("serdeLib", rs.getString("serde_lib"));
                    metadata.put("partitionColumns", split(rs.getString("partition_columns")));
                    metadata.put("rowCount", nullableLong(rs, "row_count"));
                    metadata.put("sizeBytes", nullableLong(rs, "size_bytes"));
                    metadata.put("lastSyncedAt", time(rs.getTimestamp("last_synced_at")));
                    metadata.put("demo", isDemo(rs.getString("jdbc_url"), rs.getString("tags")));
                    metadata.put("evidence", "来自 hive_table_asset；本次未发起远端 Hive JDBC 同步");
                    return new SourceAsset(HIVE_TABLE, Long.toString(datasourceId),
                            HIVE_TABLE + ":" + datasourceId + ":" + database + "." + table, table, database, "GLOBAL",
                            rs.getString("owner"), rs.getString("description"), rs.getString("tags"),
                            nullableDouble(rs, "quality_score"), metadata);
                });
    }

    private List<SourceAsset> localSources() {
        List<SourceAsset> result = new ArrayList<>();
        for (Map.Entry<String, String> entry : LOCAL_TABLES.entrySet()) {
            String table = entry.getKey();
            List<LocalColumn> columns = jdbc.query("SELECT * FROM " + table + " WHERE 1=0", rs -> {
                ResultSetMetaData metadata = rs.getMetaData();
                List<LocalColumn> found = new ArrayList<>();
                for (int index = 1; index <= metadata.getColumnCount(); index++) {
                    int nullable = metadata.isNullable(index);
                    found.add(new LocalColumn(metadata.getColumnLabel(index), metadata.getColumnTypeName(index),
                            nullable == ResultSetMetaData.columnNullableUnknown ? null
                                    : nullable == ResultSetMetaData.columnNullable,
                            index));
                }
                return found;
            });
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("source", "LOCAL_JDBC_METADATA");
            metadata.put("table", table);
            metadata.put("columns", columns);
            metadata.put("demo", false);
            metadata.put("evidence", "SELECT * FROM " + table + " WHERE 1=0 的 ResultSetMetaData；未读取业务行");
            result.add(new SourceAsset(LOCAL_TABLE, "LOCAL", LOCAL_TABLE + ":" + table, table, "LOCAL", "GLOBAL",
                    null, entry.getValue(), null, null, metadata));
        }
        return result;
    }

    private List<SourceAsset> semanticSources() {
        return jdbc.query("SELECT id,code,name,domain_code,description,metric_code,metric_expression,date_column,"
                + "dimension_whitelist,owner,enabled,version,updated_at FROM semantic_view ORDER BY code",
                (rs, rowNum) -> {
                    String code = rs.getString("code");
                    Map<String, Object> metadata = new LinkedHashMap<>();
                    metadata.put("source", "LOCAL_SEMANTIC_DEFINITION");
                    metadata.put("code", code);
                    metadata.put("metricCode", rs.getString("metric_code"));
                    metadata.put("metricExpression", rs.getString("metric_expression"));
                    metadata.put("dateColumn", rs.getString("date_column"));
                    metadata.put("dimensionWhitelist", split(rs.getString("dimension_whitelist")));
                    metadata.put("enabled", rs.getBoolean("enabled"));
                    metadata.put("version", rs.getInt("version"));
                    metadata.put("sourceUpdatedAt", time(rs.getTimestamp("updated_at")));
                    metadata.put("demo", rs.getString("description") != null
                            && rs.getString("description").toUpperCase(Locale.ROOT).contains("DEMO"));
                    return new SourceAsset(SEMANTIC_VIEW, rs.getString("id"), SEMANTIC_VIEW + ":" + code,
                            rs.getString("name"), null, rs.getString("domain_code"), rs.getString("owner"),
                            rs.getString("description"), "SEMANTIC", null, metadata);
                });
    }

    private boolean upsert(SourceAsset source) {
        String metadata = json(source.metadata());
        Long existing = jdbc.query("SELECT id FROM asset_record WHERE asset_key=?", rs -> rs.next() ? rs.getLong(1) : null,
                source.assetKey());
        if (existing == null) {
            jdbc.update("INSERT INTO asset_record(asset_type,source_id,asset_key,name,database_name,domain_code,owner,"
                    + "description,tags,certification,quality_score,metadata_json) VALUES(?,?,?,?,?,?,?,?,?,'UNCERTIFIED',?,?)",
                    source.assetType(), source.sourceId(), source.assetKey(), source.name(), source.databaseName(),
                    source.domainCode(), source.owner(), source.description(), source.tags(), source.qualityScore(), metadata);
            return true;
        }
        jdbc.update("UPDATE asset_record SET asset_type=?,source_id=?,name=?,database_name=?,quality_score=?,"
                + "metadata_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", source.assetType(), source.sourceId(),
                source.name(), source.databaseName(), source.qualityScore(), metadata, existing);
        return false;
    }

    private void appendFilters(StringBuilder where, List<Object> args, String query, String rawAssetType,
            String rawDomainCode, String rawCertification, String owner, Double minHealth, Double maxHealth) {
        if (rawAssetType != null && !rawAssetType.isBlank()) {
            where.append("AND a.asset_type=? ");
            args.add(assetType(rawAssetType));
        }
        if (rawDomainCode != null && !rawDomainCode.isBlank()) {
            String domain = DomainService.domainCode(rawDomainCode);
            where.append("AND a.domain_code=? ");
            args.add(domain);
        }
        if (rawCertification != null && !rawCertification.isBlank()) {
            String certification = rawCertification.trim().toUpperCase(Locale.ROOT);
            if (!CERTIFICATIONS.contains(certification)) {
                throw ApiException.badRequest("未知认证状态: " + certification);
            }
            where.append("AND a.certification=? ");
            args.add(certification);
        }
        if (owner != null && !owner.isBlank()) {
            where.append("AND LOWER(a.owner)=LOWER(?) ");
            args.add(bounded(owner.trim(), "owner", 120));
        }
        if (minHealth != null) {
            validateHealthBound(minHealth, "minHealth");
            where.append("AND a.health_score>=? ");
            args.add(minHealth);
        }
        if (maxHealth != null) {
            validateHealthBound(maxHealth, "maxHealth");
            where.append("AND a.health_score<=? ");
            args.add(maxHealth);
        }
        if (minHealth != null && maxHealth != null && minHealth > maxHealth) {
            throw ApiException.badRequest("minHealth 不能大于 maxHealth");
        }
        if (query != null && !query.isBlank()) {
            String like = "%" + escapeLike(bounded(query.trim(), "q", 100).toLowerCase(Locale.ROOT)) + "%";
            where.append("AND (LOWER(a.name) LIKE ? ESCAPE '\\' OR LOWER(a.asset_key) LIKE ? ESCAPE '\\' "
                    + "OR LOWER(a.description) LIKE ? ESCAPE '\\' OR LOWER(a.tags) LIKE ? ESCAPE '\\' "
                    + "OR LOWER(a.owner) LIKE ? ESCAPE '\\') ");
            for (int index = 0; index < 5; index++) {
                args.add(like);
            }
        }
    }

    private static void appendAccessibility(StringBuilder where, List<Object> args, String alias, CurrentUser user) {
        if (user.isAdmin()) {
            return;
        }
        where.append("AND (LOWER(").append(alias).append(".owner)=LOWER(?) OR LOWER(").append(alias)
                .append(".owner)=LOWER(?) OR ").append(alias).append(".domain_code IS NULL OR ").append(alias)
                .append(".domain_code='GLOBAL' OR EXISTS(SELECT 1 FROM domain_workspace d LEFT JOIN domain_member m "
                + "ON m.domain_id=d.id AND m.user_id=? WHERE d.code=").append(alias)
                .append(".domain_code AND d.enabled=TRUE AND (d.owner_id=? OR m.user_id IS NOT NULL))) ");
        args.add(user.username());
        args.add(user.displayName());
        args.add(user.id());
        args.add(user.id());
    }

    private void requireRead(StoredAsset asset) {
        CurrentUser user = AuthContext.current();
        if (user.isAdmin() || isOwner(asset, user) || asset.domainCode() == null || "GLOBAL".equals(asset.domainCode())) {
            return;
        }
        domains.requireDomainRead(asset.domainCode());
    }

    private void requireWrite(StoredAsset asset, CurrentUser user) {
        if (user.isAdmin() || isOwner(asset, user)) {
            return;
        }
        domains.requireDomainWrite(displayDomain(asset.domainCode()));
    }

    private void requireManage(StoredAsset asset, CurrentUser user) {
        if (user.isAdmin() || isOwner(asset, user)) {
            return;
        }
        domains.requireDomainManage(displayDomain(asset.domainCode()));
    }

    private static boolean isOwner(StoredAsset asset, CurrentUser user) {
        return asset.owner() != null && (asset.owner().equalsIgnoreCase(user.username())
                || asset.owner().equalsIgnoreCase(user.displayName()));
    }

    private Evaluation evaluate(StoredAsset asset) {
        QualityRules quality = qualityRules(asset);
        IssueCounts issues = issueCounts(asset.id());
        long open = issues.open() + issues.inProgress();
        HealthScore health = healthService.calculate(new HealthInput(asset.owner(), asset.domainCode(), asset.tags(),
                asset.description(), asset.certification(), asset.qualityScore(), quality.pass(), quality.fail(),
                quality.errors().size(), quality.notRun(), quality.errors(), open, issues.criticalOpen()));
        String status = !quality.errors().isEmpty() ? "ERROR"
                : quality.fail() > 0 ? "FAIL" : quality.pass() + quality.fail() + quality.notRun()
                        + quality.errors().size() == 0 ? "NOT_CONFIGURED" : quality.notRun() > 0 ? "PARTIAL" : "PASS";
        QualityView qualityView = new QualityView(status, health.qualityScore(), quality.pass(), quality.fail(),
                quality.errors().size(), quality.notRun(), quality.errors(), quality.rules());
        return new Evaluation(health, qualityView, issues);
    }

    private void refreshHealth(long assetId) {
        StoredAsset asset = loadById(assetId);
        Evaluation evaluation = evaluate(asset);
        // quality_score remains the source system's evidence; the calculated value is exposed by detail/overview.
        jdbc.update("UPDATE asset_record SET health_score=? WHERE id=?", evaluation.health().score(), assetId);
    }

    private QualityRules qualityRules(StoredAsset asset) {
        if (SEMANTIC_VIEW.equals(asset.assetType())) {
            return new QualityRules(0, 0, 0, List.of(), List.of());
        }
        String sql = "SELECT q.id,q.rule_name,q.rule_type,q.severity,q.last_status,q.last_value,q.last_run_at,"
                + "q.threshold_value,r.status AS result_status,r.actual_value,r.message,r.created_at AS result_created_at "
                + "FROM governance_quality_rule q LEFT JOIN governance_quality_result r ON r.id=("
                + "SELECT MAX(r2.id) FROM governance_quality_result r2 WHERE r2.rule_id=q.id) WHERE ";
        List<Object> args = new ArrayList<>();
        if (HIVE_TABLE.equals(asset.assetType())) {
            sql += "q.datasource_id=? AND q.database_name=? AND LOWER(q.table_name)=LOWER(?) ";
            args.add(parseLong(asset.sourceId(), "Hive datasourceId"));
            args.add(asset.databaseName());
            args.add(asset.name());
        }
        else {
            sql += "q.datasource_id IS NULL AND LOWER(q.database_name) IN ('public','local') "
                    + "AND LOWER(q.table_name)=LOWER(?) ";
            args.add(asset.name());
        }
        sql += "ORDER BY q.id LIMIT 500";
        List<QualityRuleView> rules = jdbc.query(sql, (rs, rowNum) -> {
            String status = rs.getString("result_status") == null ? rs.getString("last_status") : rs.getString("result_status");
            BigDecimal actual = rs.getBigDecimal("actual_value") == null ? rs.getBigDecimal("last_value")
                    : rs.getBigDecimal("actual_value");
            Timestamp resultTime = rs.getTimestamp("result_created_at");
            return new QualityRuleView(rs.getLong("id"), rs.getString("rule_name"), rs.getString("rule_type"),
                    rs.getString("severity"), status == null ? "NOT_RUN" : status, actual,
                    rs.getBigDecimal("threshold_value"), rs.getString("message"),
                    time(resultTime == null ? rs.getTimestamp("last_run_at") : resultTime));
        }, args.toArray());
        int pass = 0;
        int fail = 0;
        int notRun = 0;
        List<String> errors = new ArrayList<>();
        for (QualityRuleView rule : rules) {
            switch (rule.status()) {
                case "PASS" -> pass++;
                case "FAIL" -> fail++;
                case "ERROR" -> errors.add(rule.ruleName() + ": "
                        + (rule.message() == null || rule.message().isBlank() ? "质量执行 ERROR（无附加消息）" : rule.message()));
                default -> notRun++;
            }
        }
        return new QualityRules(pass, fail, notRun, List.copyOf(errors), rules);
    }

    private IssueCounts issueCounts(long assetId) {
        return jdbc.query("SELECT status,severity,COUNT(*) AS amount FROM asset_issue WHERE asset_id=? "
                + "GROUP BY status,severity", rs -> {
                    long open = 0;
                    long progress = 0;
                    long resolved = 0;
                    long verified = 0;
                    long closed = 0;
                    long critical = 0;
                    long total = 0;
                    while (rs.next()) {
                        long amount = rs.getLong("amount");
                        String status = rs.getString("status");
                        switch (status) {
                            case "OPEN" -> open += amount;
                            case "IN_PROGRESS" -> progress += amount;
                            case "RESOLVED" -> resolved += amount;
                            case "VERIFIED" -> verified += amount;
                            case "CLOSED" -> closed += amount;
                            default -> {
                            }
                        }
                        if (("OPEN".equals(status) || "IN_PROGRESS".equals(status))
                                && ("CRITICAL".equals(rs.getString("severity")) || "HIGH".equals(rs.getString("severity")))) {
                            critical += amount;
                        }
                        total += amount;
                    }
                    return new IssueCounts(open, progress, resolved, verified, closed, critical, total);
                }, assetId);
    }

    private List<AssetColumnView> columns(StoredAsset asset) {
        if (LOCAL_TABLE.equals(asset.assetType())) {
            Map<String, Object> metadata = readMetadata(asset.metadataJson());
            Object value = metadata.get("columns");
            if (value == null) {
                return List.of();
            }
            List<LocalColumn> columns = objectMapper.convertValue(value, new TypeReference<List<LocalColumn>>() {
            });
            return columns.stream().map(column -> new AssetColumnView(column.name(), column.type(), column.nullable(),
                    null, column.ordinal(), false, null, "INTERNAL", null, null, "DRAFT", null, null, false)).toList();
        }
        if (!HIVE_TABLE.equals(asset.assetType())) {
            return List.of();
        }
        List<String> json = jdbc.query("SELECT columns_json FROM hive_table_asset WHERE datasource_id=? "
                + "AND database_name=? AND table_name=?", (rs, rowNum) -> rs.getString(1),
                parseLong(asset.sourceId(), "Hive datasourceId"), asset.databaseName(), asset.name());
        if (json.isEmpty()) {
            return List.of();
        }
        List<HiveMetadata.Column> physical = read(json.get(0), new TypeReference<List<HiveMetadata.Column>>() {
        });
        Map<String, StoredPolicy> policies = new HashMap<>();
        jdbc.query("SELECT column_name,description,sensitivity,term_code,owner,review_status,quality_score,tags "
                + "FROM hive_column_policy WHERE datasource_id=? AND database_name=? AND table_name=?", rs -> {
                    while (rs.next()) {
                        StoredPolicy policy = new StoredPolicy(rs.getString("description"), rs.getString("sensitivity"),
                                rs.getString("term_code"), rs.getString("owner"), rs.getString("review_status"),
                                rs.getBigDecimal("quality_score"), rs.getString("tags"));
                        policies.put(rs.getString("column_name").toLowerCase(Locale.ROOT), policy);
                    }
                    return null;
                }, parseLong(asset.sourceId(), "Hive datasourceId"), asset.databaseName(), asset.name());
        return physical.stream().map(column -> {
            StoredPolicy policy = policies.get(column.name().toLowerCase(Locale.ROOT));
            return new AssetColumnView(column.name(), column.type(), column.nullable(), column.comment(), column.ordinal(),
                    column.partition(), policy == null || policy.description() == null ? column.comment() : policy.description(),
                    policy == null ? "INTERNAL" : policy.sensitivity(), policy == null ? null : policy.termCode(),
                    policy == null ? null : policy.owner(), policy == null ? "DRAFT" : policy.reviewStatus(),
                    policy == null ? null : policy.qualityScore(), policy == null ? null : policy.tags(), policy != null);
        }).toList();
    }

    private LineageView lineage(StoredAsset asset) {
        if (!HIVE_TABLE.equals(asset.assetType())) {
            return new LineageView(List.of(), List.of(), false);
        }
        long datasourceId = parseLong(asset.sourceId(), "Hive datasourceId");
        List<AssetLineageEdgeView> tables = jdbc.query("SELECT id,datasource_id,source_database,source_table,"
                + "target_database,target_table,transform_type,transform_sql,confidence,created_at FROM hive_lineage_edge "
                + "WHERE datasource_id=? AND ((source_database=? AND source_table=?) OR (target_database=? AND target_table=?)) "
                + "ORDER BY id LIMIT 501", (rs, rowNum) -> new AssetLineageEdgeView(rs.getLong("id"), "TABLE",
                        node(rs.getLong("datasource_id"), rs.getString("source_database"), rs.getString("source_table"), null),
                        node(rs.getLong("datasource_id"), rs.getString("target_database"), rs.getString("target_table"), null),
                        rs.getString("transform_type"), rs.getString("transform_sql"),
                        rs.getBigDecimal("confidence"), time(rs.getTimestamp("created_at"))), datasourceId,
                asset.databaseName(), asset.name(), asset.databaseName(), asset.name());
        List<AssetLineageEdgeView> columns = jdbc.query("SELECT id,datasource_id,source_database,source_table,"
                + "source_column,target_database,target_table,target_column,transform_type,expression,created_at "
                + "FROM hive_column_lineage WHERE datasource_id=? AND ((source_database=? AND source_table=?) "
                + "OR (target_database=? AND target_table=?)) ORDER BY id LIMIT 501",
                (rs, rowNum) -> new AssetLineageEdgeView(rs.getLong("id"), "COLUMN",
                        node(rs.getLong("datasource_id"), rs.getString("source_database"), rs.getString("source_table"),
                                rs.getString("source_column")),
                        node(rs.getLong("datasource_id"), rs.getString("target_database"), rs.getString("target_table"),
                                rs.getString("target_column")),
                        rs.getString("transform_type"), rs.getString("expression"), null, time(rs.getTimestamp("created_at"))),
                datasourceId, asset.databaseName(), asset.name(), asset.databaseName(), asset.name());
        boolean truncated = tables.size() > 500 || columns.size() > 500;
        return new LineageView(tables.stream().limit(500).toList(), columns.stream().limit(500).toList(), truncated);
    }

    private AssetSummary summary(StoredAsset asset) {
        IssueCounts issues = issueCounts(asset.id());
        boolean subscribed = AuthContext.find().map(user -> count(
                "SELECT COUNT(*) FROM asset_subscription WHERE asset_id=? AND user_id=?", asset.id(), user.id()) > 0)
                .orElse(false);
        boolean demo = (asset.tags() != null && asset.tags().toUpperCase(Locale.ROOT).contains("DEMO"))
                || readMetadata(asset.metadataJson()).get("demo") == Boolean.TRUE;
        return new AssetSummary(asset.id(), asset.assetType(), asset.sourceId(), asset.assetKey(), asset.name(),
                asset.databaseName(), displayDomain(asset.domainCode()), asset.owner(), asset.description(), asset.tags(),
                asset.certification(), asset.healthScore(), asset.qualityScore(), demo, issues.open() + issues.inProgress(),
                issues.total(), subscribed, asset.createdAt(), asset.updatedAt());
    }

    private AssetSummary summary(StoredAsset asset, Evaluation evaluation) {
        AssetSummary base = summary(asset);
        return new AssetSummary(base.id(), base.assetType(), base.sourceId(), base.assetKey(), base.name(),
                base.databaseName(), base.domainCode(), base.owner(), base.description(), base.tags(), base.certification(),
                evaluation.health().score(), evaluation.quality().score(), base.demo(), base.openIssueCount(),
                base.totalIssueCount(), base.subscribed(), base.createdAt(), base.updatedAt());
    }

    private StoredAsset loadAsset(String rawType, long id) {
        String type = assetType(rawType);
        StoredAsset asset = loadById(id);
        if (!type.equals(asset.assetType())) {
            throw ApiException.notFound("资产不存在: " + type + "/" + id);
        }
        return asset;
    }

    private StoredAsset loadById(long id) {
        return jdbc.query(ASSET_SELECT + "WHERE a.id=?", ASSET_MAPPER, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("资产不存在: " + id));
    }

    private StoredAsset loadByKey(String key) {
        return jdbc.query(ASSET_SELECT + "WHERE a.asset_key=?", ASSET_MAPPER, key).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("资产同步后无法读取: " + key));
    }

    private StoredIssue loadIssue(long id) {
        return jdbc.query(ISSUE_SELECT + "WHERE i.id=?", ISSUE_MAPPER, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("资产问题不存在: " + id));
    }

    private IssueView issueView(StoredIssue issue) {
        List<IssueEventView> events = jdbc.query("SELECT id,issue_id,event_type,comment,actor_id,created_at "
                + "FROM asset_issue_event WHERE issue_id=? ORDER BY id LIMIT 500", this::eventRow, issue.id());
        return new IssueView(issue.id(), issue.assetId(), issue.assetType(), issue.assetName(), issue.title(),
                issue.description(), issue.severity(), issue.status(), issue.assigneeId(), issue.dueAt(), issue.createdBy(),
                issue.createdAt(), issue.updatedAt(), events);
    }

    private ReviewView reviewRow(ResultSet rs, int rowNum) throws SQLException {
        return new ReviewView(rs.getLong("id"), rs.getLong("asset_id"), rs.getLong("reviewer_id"), rs.getString("status"),
                rs.getString("comment"), time(rs.getTimestamp("created_at")));
    }

    private IssueEventView eventRow(ResultSet rs, int rowNum) throws SQLException {
        return new IssueEventView(rs.getLong("id"), rs.getLong("issue_id"), rs.getString("event_type"),
                rs.getString("comment"), rs.getLong("actor_id"), time(rs.getTimestamp("created_at")));
    }

    private long event(long issueId, String type, String comment, long actorId) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO asset_issue_event(issue_id,event_type,comment,"
                    + "actor_id) VALUES(?,?,?,?)", new String[] { "id" });
            ps.setLong(1, issueId);
            ps.setString(2, type);
            ps.setString(3, comment);
            ps.setLong(4, actorId);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    private Long validAssignee(Long id) {
        if (id == null) {
            return null;
        }
        if (id <= 0 || count("SELECT COUNT(*) FROM app_user WHERE id=? AND enabled=TRUE", id) == 0) {
            throw ApiException.badRequest("assigneeId 必须是有效且启用的用户");
        }
        return id;
    }

    private static void checkTransition(String previous, String next) {
        if (previous.equals(next)) {
            return;
        }
        if (!STATUS_TRANSITIONS.getOrDefault(previous, Set.of()).contains(next)) {
            throw ApiException.badRequest("不允许的问题状态迁移: " + previous + " -> " + next);
        }
    }

    private static String issueStatus(String value) {
        String status = value.trim().toUpperCase(Locale.ROOT);
        if (!ISSUE_STATUSES.contains(status)) {
            throw ApiException.badRequest("status 仅允许 OPEN、IN_PROGRESS、RESOLVED、VERIFIED、CLOSED");
        }
        return status;
    }

    private static String severity(String value) {
        String severity = value == null ? "MEDIUM" : value.trim().toUpperCase(Locale.ROOT);
        if (!SEVERITIES.contains(severity)) {
            throw ApiException.badRequest("severity 仅允许 INFO、LOW、MEDIUM、HIGH、CRITICAL");
        }
        return severity;
    }

    private static String assetType(String value) {
        if (value == null) {
            throw ApiException.badRequest("assetType 不能为空");
        }
        String type = value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (!ASSET_TYPES.contains(type)) {
            throw ApiException.badRequest("assetType 仅允许 HIVE_TABLE、LOCAL_TABLE、SEMANTIC_VIEW");
        }
        return type;
    }

    private Map<String, Object> readMetadata(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return read(json, new TypeReference<LinkedHashMap<String, Object>>() {
        });
    }

    private <T> T read(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        }
        catch (Exception exception) {
            throw new IllegalStateException("资产元数据 JSON 无法解析", exception);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        }
        catch (Exception exception) {
            throw new IllegalStateException("资产元数据 JSON 无法序列化", exception);
        }
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private static StoredAsset mapAsset(ResultSet rs, int rowNum) throws SQLException {
        return new StoredAsset(rs.getLong("id"), rs.getString("asset_type"), rs.getString("source_id"),
                rs.getString("asset_key"), rs.getString("name"), rs.getString("database_name"), rs.getString("domain_code"),
                rs.getString("owner"), rs.getString("description"), rs.getString("tags"), rs.getString("certification"),
                nullableDouble(rs, "health_score"), nullableDouble(rs, "quality_score"), rs.getString("metadata_json"),
                time(rs.getTimestamp("created_at")), time(rs.getTimestamp("updated_at")));
    }

    private static StoredIssue mapIssue(ResultSet rs, int rowNum) throws SQLException {
        return new StoredIssue(rs.getLong("id"), rs.getLong("asset_id"), rs.getString("asset_type"),
                rs.getString("asset_name"), rs.getString("title"), rs.getString("description"), rs.getString("severity"),
                rs.getString("status"), nullableLong(rs, "assignee_id"), time(rs.getTimestamp("due_at")),
                rs.getLong("created_by"), time(rs.getTimestamp("created_at")), time(rs.getTimestamp("updated_at")));
    }

    private static String node(long datasourceId, String database, String table, String column) {
        return datasourceId + ":" + database + "." + table + (column == null ? "" : "." + column);
    }

    private static String displayDomain(String domain) {
        return domain == null || domain.isBlank() ? "GLOBAL" : domain;
    }

    private static long parseLong(String value, String label) {
        try {
            return Long.parseLong(value);
        }
        catch (RuntimeException exception) {
            throw new IllegalStateException(label +  "无效: " + value, exception);
        }
    }

    private static boolean isDemo(String jdbcUrl, String tags) {
        return (jdbcUrl != null && jdbcUrl.toLowerCase(Locale.ROOT).contains(".invalid"))
                || (tags != null && tags.toUpperCase(Locale.ROOT).contains("DEMO"));
    }

    private static List<String> split(String value) {
        return value == null || value.isBlank() ? List.of() : List.of(value.split(","));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        }
        else {
            ps.setLong(index, value);
        }
    }

    private static void setNullableTime(PreparedStatement ps, int index, LocalDateTime value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.TIMESTAMP);
        }
        else {
            ps.setTimestamp(index, Timestamp.valueOf(value));
        }
    }

    private static String required(String value, String field, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum) {
            throw ApiException.badRequest(field + " 不能为空且最多 " + maximum + " 字符");
        }
        return value.trim();
    }

    private static String bounded(String value, String field, int maximum) {
        if (value != null && value.length() > maximum) {
            throw ApiException.badRequest(field + " 最多 " + maximum + " 字符");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static void validateHealthBound(double value, String field) {
        if (!Double.isFinite(value) || value < 0 || value > 100) {
            throw ApiException.badRequest(field + " 必须在 0 到 100 之间");
        }
    }

    private static Map<String, String> localTables() {
        Map<String, String> tables = new LinkedHashMap<>();
        tables.put("customer", "客户主数据、分层、区域与生命周期价值");
        tables.put("product", "商品、品类、品牌、价格与成本");
        tables.put("sales_order", "订单、区域、渠道、金额、折扣与数量");
        tables.put("order_item", "订单商品明细、数量、单价与净金额");
        tables.put("category_sales_daily", "按日期、品类和区域汇总经营指标");
        tables.put("marketing_campaign", "营销投放、花费、点击与转化");
        tables.put("daily_metric", "本地业务指标及目标值");
        return Map.copyOf(tables);
    }

    private record SourceAsset(String assetType, String sourceId, String assetKey, String name, String databaseName,
            String domainCode, String owner, String description, String tags, Double qualityScore,
            Map<String, Object> metadata) {
    }

    private record StoredAsset(long id, String assetType, String sourceId, String assetKey, String name,
            String databaseName, String domainCode, String owner, String description, String tags, String certification,
            Double healthScore, Double qualityScore, String metadataJson, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    private record StoredIssue(long id, long assetId, String assetType, String assetName, String title,
            String description, String severity, String status, Long assigneeId, LocalDateTime dueAt, long createdBy,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    private record StoredPolicy(String description, String sensitivity, String termCode, String owner,
            String reviewStatus, BigDecimal qualityScore, String tags) {
    }

    private record LocalColumn(String name, String type, Boolean nullable, int ordinal) {
    }

    private record QualityRules(int pass, int fail, int notRun, List<String> errors, List<QualityRuleView> rules) {
    }

    private record Evaluation(HealthScore health, QualityView quality, IssueCounts issues) {
    }

    public record SyncResult(int hiveTables, int localTables, int semanticViews, int created, int refreshed,
            long totalAssets, LocalDateTime syncedAt, long durationMs, List<String> sources) {
    }

    public record AssetSummary(long id, String assetType, String sourceId, String assetKey, String name,
            String databaseName, String domainCode, String owner, String description, String tags, String certification,
            Double healthScore, Double qualityScore, boolean demo, long openIssueCount, long totalIssueCount,
            boolean subscribed, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record AssetOverview(long totalAssets, long certifiedAssets, double averageHealthScore, long openIssues,
            long qualityErrorAssets, Map<String, Long> byType, Map<String, Long> byDomain,
            Map<String, Long> byCertification) {
    }

    public record AssetDetail(AssetSummary asset, Map<String, Object> metadata, List<AssetColumnView> columns,
            QualityView quality, LineageView lineage, HealthScore health, IssueCounts issueCounts,
            List<ReviewView> reviewHistory, boolean subscribed) {
    }

    public record AssetColumnView(String name, String type, Boolean nullable, String comment, Integer ordinal,
            boolean partition, String description, String sensitivity, String termCode, String owner, String reviewStatus,
            BigDecimal qualityScore, String tags, boolean hasPolicy) {
    }

    public record QualityRuleView(long id, String ruleName, String ruleType, String severity, String status,
            BigDecimal actualValue, BigDecimal thresholdValue, String message, LocalDateTime evidenceAt) {
    }

    public record QualityView(String status, double score, int passRules, int failedRules, int errorRules, int notRunRules,
            List<String> errors, List<QualityRuleView> rules) {
    }

    public record AssetLineageEdgeView(long id, String scope, String source, String target, String transformType,
            String expression, BigDecimal confidence, LocalDateTime createdAt) {
    }

    public record LineageView(List<AssetLineageEdgeView> tableEdges, List<AssetLineageEdgeView> columnEdges,
            boolean truncated) {
    }

    public record IssueCounts(long open, long inProgress, long resolved, long verified, long closed, long criticalOpen,
            long total) {
    }

    public record MetadataCommand(String owner, String domainCode, String tags, String certification,
            String description) {
    }

    public record IssueCommand(Long assetId, String title, String description, String severity, Long assigneeId,
            LocalDateTime dueAt) {
    }

    public record IssueUpdateCommand(String title, String description, String severity, String status, Long assigneeId,
            LocalDateTime dueAt, Boolean clearAssignee, Boolean clearDueAt) {
    }

    public record IssueEventCommand(String eventType, String comment, String status) {
    }

    public record IssueView(long id, long assetId, String assetType, String assetName, String title, String description,
            String severity, String status, Long assigneeId, LocalDateTime dueAt, long createdBy, LocalDateTime createdAt,
            LocalDateTime updatedAt, List<IssueEventView> events) {
    }

    public record IssueEventView(long id, long issueId, String eventType, String comment, long actorId,
            LocalDateTime createdAt) {
    }

    public record ReviewCommand(String status, String comment) {
    }

    public record ReviewView(long id, long assetId, long reviewerId, String status, String comment,
            LocalDateTime createdAt) {
    }

    public record SubscriptionView(long assetId, long userId, boolean subscribed) {
    }
}
