/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** Parameterized JDBC persistence for modeling resources. */
@Repository
public class ModelingRepository {

    private static final String PROJECT_COLUMNS = "id,code,name,methodology,description,source_datasource_id,"
            + "source_schema,owner_id,status,created_at,updated_at";

    private static final String ENTITY_COLUMNS = "id,project_id,name,entity_type,grain,fields_json,description,"
            + "classification,source_mapping,created_at,updated_at";

    private static final String RELATION_COLUMNS = "id,project_id,source_entity_id,target_entity_id,relation_type,"
            + "cardinality,join_keys,description,created_at";

    private static final String GENERATION_COLUMNS = "id,project_id,dialect,status,ddl,validation_json,created_by,created_at";

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final RowMapper<ModelProject> projectMapper = this::project;

    private final RowMapper<ModelEntity> entityMapper = this::entity;

    private final RowMapper<ModelRelation> relationMapper = this::relation;

    private final RowMapper<ModelGeneration> generationMapper = this::generation;

    public ModelingRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public PageResponse<ModelProject> projects(Long ownerId, PageRequest page) {
        String where = ownerId == null ? "" : " WHERE owner_id=?";
        Object[] args = ownerId == null ? new Object[0] : new Object[] { ownerId };
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM model_project" + where, Long.class, args);
        long total = count == null ? 0 : count;
        List<ModelProject> items = List.of();
        if (page.offset() < total) {
            List<Object> pageArgs = new ArrayList<>(List.of(args));
            pageArgs.add(page.size());
            pageArgs.add(page.offset());
            items = jdbc.query("SELECT " + PROJECT_COLUMNS + " FROM model_project" + where
                    + " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?", projectMapper, pageArgs.toArray());
        }
        return PageResponse.of(items, page, total);
    }

    public ModelProject project(long id) {
        return jdbc.query("SELECT " + PROJECT_COLUMNS + " FROM model_project WHERE id=?", projectMapper, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("模型项目不存在: " + id));
    }

    public ModelProject insertProject(String code, String name, String methodology, String description,
            Long datasourceId, String sourceSchema, long ownerId) {
        long id = insert("INSERT INTO model_project(code,name,methodology,description,source_datasource_id,"
                + "source_schema,owner_id,status) VALUES(?,?,?,?,?,?,?,'DRAFT')",
                code, name, methodology, description, datasourceId, sourceSchema, ownerId);
        return project(id);
    }

    public void updateProject(long id, String code, String name, String methodology, String description,
            Long datasourceId, String sourceSchema, String status) {
        jdbc.update("UPDATE model_project SET code=?,name=?,methodology=?,description=?,source_datasource_id=?,"
                + "source_schema=?,status=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                code, name, methodology, description, datasourceId, sourceSchema, status, id);
    }

    public void deleteProject(long id) {
        jdbc.update("DELETE FROM model_generation WHERE project_id=?", id);
        jdbc.update("DELETE FROM model_validation WHERE project_id=?", id);
        jdbc.update("DELETE FROM model_relation WHERE project_id=?", id);
        jdbc.update("DELETE FROM model_entity WHERE project_id=?", id);
        jdbc.update("DELETE FROM model_project WHERE id=?", id);
    }

    public List<ModelEntity> entities(long projectId) {
        return jdbc.query("SELECT " + ENTITY_COLUMNS + " FROM model_entity WHERE project_id=? ORDER BY id",
                entityMapper, projectId);
    }

    public ModelEntity entity(long id) {
        return jdbc.query("SELECT " + ENTITY_COLUMNS + " FROM model_entity WHERE id=?", entityMapper, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("模型实体不存在: " + id));
    }

    public ModelEntity insertEntity(long projectId, String name, String entityType, String grain,
            List<ModelField> fields, String description, String classification, String sourceMapping) {
        long id = insert("INSERT INTO model_entity(project_id,name,entity_type,grain,fields_json,description,"
                + "classification,source_mapping) VALUES(?,?,?,?,?,?,?,?)",
                projectId, name, entityType, grain, json(fields), description, classification, sourceMapping);
        touchProject(projectId);
        return entity(id);
    }

    public void updateEntity(long id, String name, String entityType, String grain, List<ModelField> fields,
            String description, String classification, String sourceMapping) {
        jdbc.update("UPDATE model_entity SET name=?,entity_type=?,grain=?,fields_json=?,description=?,classification=?,"
                + "source_mapping=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                name, entityType, grain, json(fields), description, classification, sourceMapping, id);
        touchProject(entity(id).projectId());
    }

    public void deleteEntity(long id) {
        long projectId = entity(id).projectId();
        jdbc.update("DELETE FROM model_relation WHERE source_entity_id=? OR target_entity_id=?", id, id);
        jdbc.update("DELETE FROM model_entity WHERE id=?", id);
        touchProject(projectId);
    }

    public List<ModelRelation> relations(long projectId) {
        return jdbc.query("SELECT " + RELATION_COLUMNS + " FROM model_relation WHERE project_id=? ORDER BY id",
                relationMapper, projectId);
    }

    public ModelRelation relation(long id) {
        return jdbc.query("SELECT " + RELATION_COLUMNS + " FROM model_relation WHERE id=?", relationMapper, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("模型关系不存在: " + id));
    }

    public ModelRelation insertRelation(long projectId, long sourceId, long targetId, String relationType,
            String cardinality, String joinKeys, String description) {
        long id = insert("INSERT INTO model_relation(project_id,source_entity_id,target_entity_id,relation_type,"
                + "cardinality,join_keys,description) VALUES(?,?,?,?,?,?,?)",
                projectId, sourceId, targetId, relationType, cardinality, joinKeys, description);
        touchProject(projectId);
        return relation(id);
    }

    public void deleteRelation(long id) {
        long projectId = relation(id).projectId();
        jdbc.update("DELETE FROM model_relation WHERE id=?", id);
        touchProject(projectId);
    }

    public List<ModelGeneration> generations(long projectId) {
        return jdbc.query("SELECT " + GENERATION_COLUMNS + " FROM model_generation WHERE project_id=? ORDER BY id DESC",
                generationMapper, projectId);
    }

    public ModelGeneration generation(long id) {
        return jdbc.query("SELECT " + GENERATION_COLUMNS + " FROM model_generation WHERE id=?", generationMapper, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("生成历史不存在: " + id));
    }

    public ModelGeneration insertGeneration(long projectId, String dialect, String status, String ddl,
            String validationJson, long createdBy) {
        long id = insert("INSERT INTO model_generation(project_id,dialect,status,ddl,validation_json,created_by) "
                + "VALUES(?,?,?,?,?,?)", projectId, dialect, status, ddl, validationJson, createdBy);
        return generation(id);
    }

    public void insertValidation(long projectId, String status, String findingsJson) {
        jdbc.update("INSERT INTO model_validation(project_id,status,findings_json) VALUES(?,?,?)",
                projectId, status, findingsJson);
    }

    public void replaceDesign(long projectId, List<ModelEntity> entities, List<ModelRelation> relations,
            String assumptionsJson) {
        jdbc.update("DELETE FROM model_relation WHERE project_id=?", projectId);
        jdbc.update("DELETE FROM model_entity WHERE project_id=?", projectId);
        for (ModelEntity entity : entities) {
            insertEntity(projectId, entity.name(), entity.entityType(), entity.grain(), entity.fields(),
                    entity.description(), entity.classification(), entity.sourceMapping());
        }
        // Auto-design relations use entity names as stable temporary identities.
        for (ModelRelation relation : relations) {
            ModelEntity source = entities.stream().filter(item -> item.id() == relation.sourceEntityId()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("自动设计包含无效来源实体"));
            ModelEntity target = entities.stream().filter(item -> item.id() == relation.targetEntityId()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("自动设计包含无效目标实体"));
            long sourceId = entityId(projectId, source.name());
            long targetId = entityId(projectId, target.name());
            insertRelation(projectId, sourceId, targetId, relation.relationType(), relation.cardinality(),
                    relation.joinKeys(), relation.description());
        }
        insertValidation(projectId, "AUTO_DESIGNED", assumptionsJson);
        touchProject(projectId);
    }

    public long entityId(long projectId, String name) {
        Long id = jdbc.query("SELECT id FROM model_entity WHERE project_id=? AND name=?",
                result -> result.next() ? result.getLong(1) : null, projectId, name);
        if (id == null) {
            throw new IllegalStateException("自动设计实体持久化失败: " + name);
        }
        return id;
    }

    public boolean entityNameExists(long projectId, String name, Long excludedId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM model_entity WHERE project_id=? AND LOWER(name)=LOWER(?) "
                + "AND (? IS NULL OR id<>?)", Long.class, projectId, name, excludedId, excludedId);
        return count != null && count > 0;
    }

    public boolean projectCodeExists(String code, Long excludedId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM model_project WHERE LOWER(code)=LOWER(?) "
                + "AND (? IS NULL OR id<>?)", Long.class, code, excludedId, excludedId);
        return count != null && count > 0;
    }

    public boolean relationExists(long projectId, long sourceId, long targetId, String relationType) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM model_relation WHERE project_id=? "
                + "AND source_entity_id=? AND target_entity_id=? AND relation_type=?", Long.class,
                projectId, sourceId, targetId, relationType);
        return count != null && count > 0;
    }

    public String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("模型 JSON 序列化失败", exception);
        }
    }

    private ModelProjectDetail detail(ModelProject project) {
        return new ModelProjectDetail(project, entities(project.id()), relations(project.id()), generations(project.id()));
    }

    public ModelProjectDetail detail(long projectId) {
        return detail(project(projectId));
    }

    private long insert(String sql, Object... arguments) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[] { "id" });
            for (int i = 0; i < arguments.length; i++) {
                statement.setObject(i + 1, arguments[i]);
            }
            return statement;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("数据库未返回模型记录 ID");
        }
        return keys.getKey().longValue();
    }

    private void touchProject(long projectId) {
        jdbc.update("UPDATE model_project SET updated_at=CURRENT_TIMESTAMP WHERE id=?", projectId);
    }

    private ModelProject project(ResultSet result, int rowNum) throws SQLException {
        Long datasourceId = (Long) result.getObject("source_datasource_id", Long.class);
        return new ModelProject(result.getLong("id"), result.getString("code"), result.getString("name"),
                result.getString("methodology"), result.getString("description"), datasourceId,
                result.getString("source_schema"), result.getLong("owner_id"), result.getString("status"),
                dateTime(result, "created_at"), dateTime(result, "updated_at"));
    }

    private ModelEntity entity(ResultSet result, int rowNum) throws SQLException {
        return new ModelEntity(result.getLong("id"), result.getLong("project_id"), result.getString("name"),
                result.getString("entity_type"), result.getString("grain"), fields(result.getString("fields_json")),
                result.getString("description"), result.getString("classification"), result.getString("source_mapping"),
                dateTime(result, "created_at"), dateTime(result, "updated_at"));
    }

    private ModelRelation relation(ResultSet result, int rowNum) throws SQLException {
        return new ModelRelation(result.getLong("id"), result.getLong("project_id"),
                result.getLong("source_entity_id"), result.getLong("target_entity_id"),
                result.getString("relation_type"), result.getString("cardinality"), result.getString("join_keys"),
                result.getString("description"), dateTime(result, "created_at"));
    }

    private ModelGeneration generation(ResultSet result, int rowNum) throws SQLException {
        return new ModelGeneration(result.getLong("id"), result.getLong("project_id"), result.getString("dialect"),
                result.getString("status"), result.getString("ddl"), result.getString("validation_json"),
                result.getLong("created_by"), dateTime(result, "created_at"));
    }

    private List<ModelField> fields(String json) {
        try {
            List<ModelField> fields = objectMapper.readValue(json, new TypeReference<>() { });
            return fields == null ? List.of() : fields;
        }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("模型字段 JSON 损坏", exception);
        }
    }

    private static LocalDateTime dateTime(ResultSet result, String column) throws SQLException {
        Timestamp timestamp = result.getTimestamp(column);
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
