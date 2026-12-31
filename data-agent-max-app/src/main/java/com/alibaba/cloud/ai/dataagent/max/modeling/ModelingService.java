/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ModelingService {

    private final ModelingRepository repository;

    private final ModelValidator validator;

    private final ModelDdlGenerator ddlGenerator;

    private final ModelMetadataReader metadataReader;

    private final ModelAutoDesigner autoDesigner;

    public ModelingService(ModelingRepository repository, ModelValidator validator, ModelDdlGenerator ddlGenerator,
            ModelMetadataReader metadataReader, ModelAutoDesigner autoDesigner) {
        this.repository = repository;
        this.validator = validator;
        this.ddlGenerator = ddlGenerator;
        this.metadataReader = metadataReader;
        this.autoDesigner = autoDesigner;
    }

    public PageResponse<ModelProject> list(CurrentUser user, Integer page, Integer size) {
        return repository.projects(user.isAdmin() ? null : user.id(), PageRequest.of(page, size));
    }

    public ModelProjectDetail get(long id, CurrentUser user) {
        ModelProjectDetail detail = repository.detail(id);
        requireOwner(detail.project(), user);
        return detail;
    }

    @Transactional
    public ModelProjectDetail createProject(ProjectRequest request, CurrentUser user) {
        String code = code(request.code());
        if (repository.projectCodeExists(code, null)) {
            throw ApiException.badRequest("项目 code 已存在: " + code);
        }
        String name = ModelIdentifiers.required(request.name(), "项目名称", 160);
        String methodology = methodology(request.methodology());
        String description = ModelIdentifiers.bounded(request.description(), "项目描述", 2000);
        String schema = schema(request.sourceSchema());
        ModelProject project = repository.insertProject(code, name, methodology, description,
                request.sourceDatasourceId(), schema, user.id());
        return repository.detail(project.id());
    }

    @Transactional
    public ModelProjectDetail updateProject(long id, ProjectRequest request, CurrentUser user) {
        ModelProject current = repository.project(id);
        requireOwner(current, user);
        String code = request.code() == null ? current.code() : code(request.code());
        if (repository.projectCodeExists(code, id)) {
            throw ApiException.badRequest("项目 code 已存在: " + code);
        }
        String name = request.name() == null ? current.name() : ModelIdentifiers.required(request.name(), "项目名称", 160);
        String methodology = request.methodology() == null ? current.methodology() : methodology(request.methodology());
        String description = request.description() == null ? current.description()
                : ModelIdentifiers.bounded(request.description(), "项目描述", 2000);
        Long datasourceId = request.sourceDatasourceId() == null ? current.sourceDatasourceId()
                : request.sourceDatasourceId();
        String schema = request.sourceSchema() == null ? current.sourceSchema() : schema(request.sourceSchema());
        String status = request.status() == null ? current.status()
                : ModelIdentifiers.enumValue(request.status(), "项目状态", "DRAFT", "VALIDATED", "ARCHIVED");
        repository.updateProject(id, code, name, methodology, description, datasourceId, schema, status);
        return repository.detail(id);
    }

    @Transactional
    public void deleteProject(long id, CurrentUser user) {
        requireOwner(repository.project(id), user);
        repository.deleteProject(id);
    }

    @Transactional
    public ModelEntity createEntity(long projectId, EntityRequest request, CurrentUser user) {
        ModelProject project = repository.project(projectId);
        requireOwner(project, user);
        CheckedEntity checked = entity(projectId, project.methodology(), request, null);
        return repository.insertEntity(projectId, checked.name(), checked.entityType(), checked.grain(), checked.fields(),
                checked.description(), checked.classification(), checked.sourceMapping());
    }

    @Transactional
    public ModelEntity updateEntity(long id, EntityRequest request, CurrentUser user) {
        ModelEntity current = repository.entity(id);
        ModelProject project = repository.project(current.projectId());
        requireOwner(project, user);
        EntityRequest merged = new EntityRequest(
                request.name() == null ? current.name() : request.name(),
                request.entityType() == null ? current.entityType() : request.entityType(),
                request.grain() == null ? current.grain() : request.grain(),
                request.fields() == null ? current.fields() : request.fields(),
                request.description() == null ? current.description() : request.description(),
                request.classification() == null ? current.classification() : request.classification(),
                request.sourceMapping() == null ? current.sourceMapping() : request.sourceMapping());
        CheckedEntity checked = entity(project.id(), project.methodology(), merged, id);
        repository.updateEntity(id, checked.name(), checked.entityType(), checked.grain(), checked.fields(),
                checked.description(), checked.classification(), checked.sourceMapping());
        return repository.entity(id);
    }

    @Transactional
    public void deleteEntity(long id, CurrentUser user) {
        ModelEntity entity = repository.entity(id);
        requireOwner(repository.project(entity.projectId()), user);
        repository.deleteEntity(id);
    }

    @Transactional
    public ModelRelation createRelation(long projectId, RelationRequest request, CurrentUser user) {
        ModelProject project = repository.project(projectId);
        requireOwner(project, user);
        if (request.sourceEntityId() == null || request.targetEntityId() == null) {
            throw ApiException.badRequest("关系来源和目标实体不能为空");
        }
        ModelEntity source = repository.entity(request.sourceEntityId());
        ModelEntity target = repository.entity(request.targetEntityId());
        if (source.projectId() != projectId || target.projectId() != projectId) {
            throw ApiException.badRequest("关系两端必须属于同一个项目");
        }
        String type = relationType(request.relationType());
        if (repository.relationExists(projectId, source.id(), target.id(), type)) {
            throw ApiException.badRequest("相同关系已存在");
        }
        String cardinality = request.cardinality() == null ? "MANY_TO_ONE"
                : ModelIdentifiers.enumValue(request.cardinality(), "关系基数", "ONE_TO_ONE", "ONE_TO_MANY",
                        "MANY_TO_ONE", "MANY_TO_MANY");
        return repository.insertRelation(projectId, source.id(), target.id(), type, cardinality,
                ModelIdentifiers.bounded(request.joinKeys(), "连接键", 1000),
                ModelIdentifiers.bounded(request.description(), "关系描述", 1000));
    }

    @Transactional
    public void deleteRelation(long id, CurrentUser user) {
        ModelRelation relation = repository.relation(id);
        requireOwner(repository.project(relation.projectId()), user);
        repository.deleteRelation(id);
    }

    public ModelValidationResult validate(long id, CurrentUser user) {
        ModelProjectDetail detail = get(id, user);
        ModelValidationResult result = validator.validate(detail);
        repository.insertValidation(id, result.status(), repository.json(result.findings()));
        return result;
    }

    @Transactional
    public AutoDesignResult autoDesign(long id, CurrentUser user) {
        ModelProject project = repository.project(id);
        requireOwner(project, user);
        // Fetch first: connector errors leave the existing editable model untouched.
        ModelMetadataReader.SourceSnapshot snapshot = metadataReader.read(project);
        ModelAutoDesigner.Design design = autoDesigner.design(project, snapshot);
        repository.replaceDesign(id, design.entities(), design.relations(),
                repository.json(new AssumptionsEvidence(design.assumptions(), design.sourceTableCount())));
        return new AutoDesignResult(repository.detail(id), design.assumptions(), design.sourceTableCount());
    }

    public ModelGeneration generate(long id, GenerateRequest request, CurrentUser user) {
        ModelProjectDetail detail = get(id, user);
        if (request == null || request.dialect() == null) {
            throw ApiException.badRequest("DDL 方言不能为空");
        }
        String dialect = ModelIdentifiers.enumValue(request.dialect(), "DDL 方言", "H2", "POSTGRESQL", "HIVE");
        ModelValidationResult validation = validator.validate(detail);
        repository.insertValidation(id, validation.status(), repository.json(validation.findings()));
        if (!validation.valid()) {
            String first = validation.findings().stream().filter(finding -> "ERROR".equals(finding.severity()))
                    .findFirst().map(ModelValidationResult.Finding::message).orElse("模型校验失败");
            throw ApiException.badRequest("模型校验失败，不能生成 DDL: " + first);
        }
        String ddl = ddlGenerator.generate(detail, dialect);
        return repository.insertGeneration(id, dialect, "GENERATED", ddl,
                repository.json(validation.findings()), user.id());
    }

    public ModelGeneration generationForDownload(long generationId, CurrentUser user) {
        ModelGeneration generation = repository.generation(generationId);
        requireOwner(repository.project(generation.projectId()), user);
        return generation;
    }

    private CheckedEntity entity(long projectId, String methodology, EntityRequest request, Long excludedId) {
        String name = ModelIdentifiers.identifier(ModelIdentifiers.required(request.name(), "实体名称", 128), "实体名称");
        if (repository.entityNameExists(projectId, name, excludedId)) {
            throw ApiException.badRequest("项目内实体名称已存在: " + name);
        }
        String type = entityType(methodology, request.entityType());
        List<ModelField> fields = request.fields() == null ? List.of() : request.fields();
        if (fields.size() > 500) {
            throw ApiException.badRequest("单实体字段不能超过 500 个");
        }
        Set<String> names = new HashSet<>();
        for (ModelField field : fields) {
            ModelIdentifiers.identifier(field.name(), "字段名称");
            if (!names.add(field.name().toLowerCase(Locale.ROOT))) {
                throw ApiException.badRequest("实体内字段名称重复: " + field.name());
            }
            // Validate against the same type allow-list used by generation, without emitting SQL.
            ddlGenerator.sqlType(field.type(), "H2");
            ModelIdentifiers.bounded(field.description(), "字段描述", 2000);
        }
        return new CheckedEntity(name, type, ModelIdentifiers.bounded(request.grain(), "粒度", 1000), List.copyOf(fields),
                ModelIdentifiers.bounded(request.description(), "实体描述", 2000),
                request.classification() == null ? null : ModelIdentifiers.enumValue(request.classification(), "数据分级",
                        "PUBLIC", "INTERNAL", "CONFIDENTIAL", "SECRET", "AUTO_DESIGNED"),
                ModelIdentifiers.bounded(request.sourceMapping(), "来源映射", 1000));
    }

    private static String entityType(String methodology, String value) {
        String type = ModelIdentifiers.required(value, "实体类型", 40).toUpperCase(Locale.ROOT);
        Set<String> allowed = switch (methodology) {
            case "KIMBALL" -> Set.of("FACT", "DIMENSION");
            case "SNOWFLAKE" -> Set.of("FACT", "DIMENSION", "NORMALIZED");
            case "DATA_VAULT" -> Set.of("HUB", "LINK", "SATELLITE");
            default -> Set.of();
        };
        if (!allowed.contains(type)) {
            throw ApiException.badRequest(methodology + " 不支持实体类型: " + type);
        }
        return type;
    }

    private static String methodology(String value) {
        return ModelIdentifiers.enumValue(value, "建模方法", "KIMBALL", "SNOWFLAKE", "DATA_VAULT");
    }

    private static String code(String value) {
        return ModelIdentifiers.bounded(ModelIdentifiers.identifier(value, "项目 code"), "项目 code", 80);
    }

    private static String schema(String value) {
        return value == null || value.isBlank() ? null : ModelIdentifiers.identifier(value, "来源 schema");
    }

    private static String relationType(String value) {
        String type = ModelIdentifiers.required(value, "关系类型", 40).toUpperCase(Locale.ROOT);
        if (!type.matches("[A-Z][A-Z0-9_]{0,39}")) {
            throw ApiException.badRequest("关系类型只能包含大写字母、数字和下划线");
        }
        return type;
    }

    private static void requireOwner(ModelProject project, CurrentUser user) {
        if (user == null || (!user.isAdmin() && project.ownerId() != user.id())) {
            throw ApiException.forbidden("只有项目所有者或管理员可以访问该模型");
        }
    }

    public record ProjectRequest(String code, String name, String methodology, String description,
            Long sourceDatasourceId, String sourceSchema, String status) {
    }

    public record EntityRequest(String name, String entityType, String grain, List<ModelField> fields,
            String description, String classification, String sourceMapping) {
    }

    public record RelationRequest(Long sourceEntityId, Long targetEntityId, String relationType,
            String cardinality, String joinKeys, String description) {
    }

    public record GenerateRequest(String dialect) {
    }

    public record AssumptionsEvidence(List<String> assumptions, int sourceTableCount) {
    }

    private record CheckedEntity(String name, String entityType, String grain, List<ModelField> fields,
            String description, String classification, String sourceMapping) {
    }
}
