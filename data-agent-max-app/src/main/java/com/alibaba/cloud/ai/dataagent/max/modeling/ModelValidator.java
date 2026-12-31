/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/** Deterministic cross-entity validation. Draft persistence and generation share these rules. */
@Component
public class ModelValidator {

    private static final Pattern NUMERIC_TYPE = Pattern.compile("(?i)(?:TINYINT|SMALLINT|INT|INTEGER|BIGINT|"
            + "DECIMAL|NUMERIC|NUMBER|FLOAT|DOUBLE|REAL)(?:\\s*\\(.*\\))?");

    public ModelValidationResult validate(ModelProjectDetail detail) {
        List<ModelValidationResult.Finding> findings = new ArrayList<>();
        ModelProject project = detail.project();
        Map<Long, ModelEntity> entities = new LinkedHashMap<>();
        Set<String> entityNames = new HashSet<>();
        for (ModelEntity entity : detail.entities()) {
            if (entities.put(entity.id(), entity) != null || !entityNames.add(normalize(entity.name()))) {
                findings.add(ModelValidationResult.Finding.error("DUPLICATE_NAME",
                        "实体名称或 ID 重复: " + entity.name(), entity.id(), null));
            }
            validateFields(entity, findings);
        }
        if (detail.entities().isEmpty()) {
            findings.add(ModelValidationResult.Finding.error("EMPTY_MODEL", "项目至少需要一个实体"));
        }

        Map<Long, Set<Long>> graph = new HashMap<>();
        entities.keySet().forEach(id -> graph.put(id, new LinkedHashSet<>()));
        Set<String> relationKeys = new HashSet<>();
        for (ModelRelation relation : detail.relations()) {
            ModelEntity source = entities.get(relation.sourceEntityId());
            ModelEntity target = entities.get(relation.targetEntityId());
            if (source == null || target == null) {
                findings.add(ModelValidationResult.Finding.error("ORPHAN_RELATION", "关系引用了不存在的实体",
                        null, relation.id()));
                continue;
            }
            String key = Math.min(source.id(), target.id()) + ":" + Math.max(source.id(), target.id()) + ":"
                    + normalize(relation.relationType());
            if (!relationKeys.add(key)) {
                findings.add(ModelValidationResult.Finding.error("DUPLICATE_KEY", "重复关系键: " + key,
                        null, relation.id()));
            }
            graph.get(source.id()).add(target.id());
            graph.get(target.id()).add(source.id());
            if (source.id() == target.id()) {
                findings.add(ModelValidationResult.Finding.error("CYCLIC_RELATION", "实体不能关联自身: " + source.name(),
                        source.id(), relation.id()));
            }
            if (relation.joinKeys() == null || relation.joinKeys().isBlank()) {
                findings.add(ModelValidationResult.Finding.error("MISSING_JOIN_KEY",
                        source.name() + " → " + target.name() + " 缺少连接键", null, relation.id()));
            }
            else {
                validateJoinKeys(relation, source, target, findings);
            }
        }
        for (ModelEntity entity : detail.entities()) {
            if (graph.getOrDefault(entity.id(), Set.of()).isEmpty()) {
                findings.add(ModelValidationResult.Finding.error("ORPHAN_ENTITY",
                        "实体没有任何关系: " + entity.name(), entity.id(), null));
            }
        }
        detectCycles(entities, graph, findings);

        switch (project.methodology()) {
            case "KIMBALL" -> validateKimball(detail, entities, graph, findings);
            case "SNOWFLAKE" -> validateSnowflake(detail, entities, graph, findings);
            case "DATA_VAULT" -> validateDataVault(detail, entities, graph, findings);
            default -> findings.add(ModelValidationResult.Finding.error("INVALID_METHOD", "不支持的建模方法"));
        }
        return new ModelValidationResult(project.id(), findings.stream().anyMatch(f -> "ERROR".equals(f.severity()))
                ? "INVALID" : "VALID", findings);
    }

    private void validateFields(ModelEntity entity, List<ModelValidationResult.Finding> findings) {
        Set<String> names = new HashSet<>();
        if (entity.fields().isEmpty()) {
            findings.add(ModelValidationResult.Finding.error("EMPTY_ENTITY", "实体没有字段: " + entity.name(),
                    entity.id(), null));
        }
        for (ModelField field : entity.fields()) {
            if (!ModelIdentifiers.isIdentifier(field.name())) {
                findings.add(ModelValidationResult.Finding.error("INVALID_IDENTIFIER",
                        "非法字段标识符: " + field.name(), entity.id(), null));
            }
            if (!names.add(normalize(field.name()))) {
                findings.add(ModelValidationResult.Finding.error("DUPLICATE_NAME",
                        "实体 " + entity.name() + " 中字段重复: " + field.name(), entity.id(), null));
            }
            if (field.type() == null || field.type().isBlank()) {
                findings.add(ModelValidationResult.Finding.error("MISSING_TYPE",
                        "字段缺少类型: " + field.name(), entity.id(), null));
            }
        }
    }

    private void validateKimball(ModelProjectDetail detail, Map<Long, ModelEntity> entities,
            Map<Long, Set<Long>> graph, List<ModelValidationResult.Finding> findings) {
        for (ModelEntity entity : detail.entities()) {
            if ("FACT".equals(entity.entityType())) {
                validateFact(entity, graph, findings);
            }
            else if ("DIMENSION".equals(entity.entityType())) {
                requireKey(entity, findings);
            }
            else {
                findings.add(ModelValidationResult.Finding.error("INVALID_ENTITY_TYPE",
                        "Kimball 仅支持 FACT/DIMENSION: " + entity.name(), entity.id(), null));
            }
        }
    }

    private void validateSnowflake(ModelProjectDetail detail, Map<Long, ModelEntity> entities,
            Map<Long, Set<Long>> graph, List<ModelValidationResult.Finding> findings) {
        Set<Long> facts = new HashSet<>();
        for (ModelEntity entity : detail.entities()) {
            switch (entity.entityType()) {
                case "FACT" -> {
                    facts.add(entity.id());
                    validateFact(entity, graph, findings);
                }
                case "DIMENSION", "NORMALIZED" -> requireKey(entity, findings);
                default -> findings.add(ModelValidationResult.Finding.error("INVALID_ENTITY_TYPE",
                        "Snowflake 仅支持 FACT/DIMENSION/NORMALIZED: " + entity.name(), entity.id(), null));
            }
        }
        Set<Long> reachable = reachable(facts, graph);
        for (ModelEntity entity : detail.entities()) {
            if (!reachable.contains(entity.id())) {
                findings.add(ModelValidationResult.Finding.error("INVALID_NORMALIZATION_HIERARCHY",
                        "规范化层级未连接到事实表: " + entity.name(), entity.id(), null));
            }
        }
        if (detail.entities().stream().noneMatch(entity -> "DIMENSION".equals(entity.entityType()))) {
            findings.add(ModelValidationResult.Finding.error("INCOMPLETE_FACT", "Snowflake 项目至少需要一个维度"));
        }
    }

    private void validateDataVault(ModelProjectDetail detail, Map<Long, ModelEntity> entities,
            Map<Long, Set<Long>> graph, List<ModelValidationResult.Finding> findings) {
        for (ModelEntity entity : detail.entities()) {
            String type = entity.entityType();
            if (!Set.of("HUB", "LINK", "SATELLITE").contains(type)) {
                findings.add(ModelValidationResult.Finding.error("INVALID_ENTITY_TYPE",
                        "Data Vault 仅支持 HUB/LINK/SATELLITE: " + entity.name(), entity.id(), null));
                continue;
            }
            long hashKeys = entity.fields().stream().filter(ModelField::hashKey).count();
            long businessKeys = entity.fields().stream().filter(ModelField::businessKey).count();
            long loadTimestamps = entity.fields().stream().filter(ModelField::loadTimestamp).count();
            long recordSources = entity.fields().stream().filter(ModelField::recordSource).count();
            if (hashKeys < 1 || (!"LINK".equals(type) && hashKeys > 1)) {
                findings.add(ModelValidationResult.Finding.error("INVALID_HASH_KEY",
                        entity.name() + " 的 hashKey 数量不符合 " + type + " 规则", entity.id(), null));
            }
            if ("HUB".equals(type) && businessKeys < 1) {
                findings.add(ModelValidationResult.Finding.error("MISSING_BUSINESS_KEY",
                        "HUB 至少需要一个 businessKey: " + entity.name(), entity.id(), null));
            }
            if (loadTimestamps != 1 || recordSources != 1) {
                findings.add(ModelValidationResult.Finding.error("INVALID_RECORD_SOURCE",
                        entity.name() + " 必须各有一个 loadTimestamp 和 recordSource 字段", entity.id(), null));
            }
            if ("SATELLITE".equals(type)) {
                List<ModelEntity> parents = graph.getOrDefault(entity.id(), Set.of()).stream().map(entities::get)
                        .filter(parent -> parent != null && Set.of("HUB", "LINK").contains(parent.entityType())).toList();
                if (parents.size() != 1 || graph.getOrDefault(entity.id(), Set.of()).size() != 1) {
                    findings.add(ModelValidationResult.Finding.error("INVALID_DATA_VAULT_REFERENCE",
                            "SATELLITE 必须且只能引用一个 HUB 或 LINK: " + entity.name(), entity.id(), null));
                }
            }
            if ("LINK".equals(type)) {
                long hubs = graph.getOrDefault(entity.id(), Set.of()).stream().map(entities::get)
                        .filter(parent -> parent != null && "HUB".equals(parent.entityType())).count();
                if (hubs < 2) {
                    findings.add(ModelValidationResult.Finding.error("INVALID_DATA_VAULT_REFERENCE",
                            "LINK 至少需要两个 HUB 引用: " + entity.name(), entity.id(), null));
                }
            }
        }
        for (ModelRelation relation : detail.relations()) {
            ModelEntity source = entities.get(relation.sourceEntityId());
            ModelEntity target = entities.get(relation.targetEntityId());
            if (source == null || target == null) {
                continue;
            }
            String sourceType = source.entityType();
            String targetType = target.entityType();
            boolean valid = ("SATELLITE".equals(sourceType) && Set.of("HUB", "LINK").contains(targetType))
                    || ("SATELLITE".equals(targetType) && Set.of("HUB", "LINK").contains(sourceType))
                    || ("LINK".equals(sourceType) && "HUB".equals(targetType))
                    || ("LINK".equals(targetType) && "HUB".equals(sourceType));
            if (!valid) {
                findings.add(ModelValidationResult.Finding.error("INVALID_DATA_VAULT_REFERENCE",
                        "不允许的 Data Vault 引用: " + source.entityType() + " → " + target.entityType(),
                        null, relation.id()));
            }
        }
    }

    private static void validateFact(ModelEntity entity, Map<Long, Set<Long>> graph,
            List<ModelValidationResult.Finding> findings) {
        if (entity.grain() == null || entity.grain().isBlank()) {
            findings.add(ModelValidationResult.Finding.error("MISSING_GRAIN",
                    "事实表必须声明粒度: " + entity.name(), entity.id(), null));
        }
        boolean measure = entity.fields().stream().anyMatch(field -> !field.pk() && !field.businessKey()
                && NUMERIC_TYPE.matcher(field.type() == null ? "" : field.type()).matches());
        if (!measure) {
            findings.add(ModelValidationResult.Finding.error("MISSING_MEASURE",
                    "事实表至少需要一个数值度量: " + entity.name(), entity.id(), null));
        }
        boolean dimension = graph.getOrDefault(entity.id(), Set.of()).contains(entity.id())
                || !graph.getOrDefault(entity.id(), Set.of()).isEmpty();
        if (!dimension) {
            findings.add(ModelValidationResult.Finding.error("INCOMPLETE_FACT",
                    "事实表没有维度关系: " + entity.name(), entity.id(), null));
        }
        requireKey(entity, findings);
    }

    private static void requireKey(ModelEntity entity, List<ModelValidationResult.Finding> findings) {
        if (entity.fields().stream().noneMatch(field -> field.pk() || field.businessKey() || field.hashKey())) {
            findings.add(ModelValidationResult.Finding.error("MISSING_KEY",
                    "实体缺少主键或业务键: " + entity.name(), entity.id(), null));
        }
    }

    private static void validateJoinKeys(ModelRelation relation, ModelEntity source, ModelEntity target,
            List<ModelValidationResult.Finding> findings) {
        Set<String> sourceFields = new HashSet<>();
        source.fields().forEach(field -> sourceFields.add(normalize(field.name())));
        Set<String> targetFields = new HashSet<>();
        target.fields().forEach(field -> targetFields.add(normalize(field.name())));
        for (String item : relation.joinKeys().split(",")) {
            String[] pair = item.trim().split("=", -1);
            if (pair.length != 2 || !ModelIdentifiers.isIdentifier(pair[0].trim())
                    || !ModelIdentifiers.isIdentifier(pair[1].trim())
                    || !sourceFields.contains(normalize(pair[0].trim()))
                    || !targetFields.contains(normalize(pair[1].trim()))) {
                findings.add(ModelValidationResult.Finding.error("INVALID_JOIN_KEY",
                        "连接键必须是 sourceField=targetField 且字段存在: " + item, null, relation.id()));
            }
        }
    }

    private static void detectCycles(Map<Long, ModelEntity> entities, Map<Long, Set<Long>> graph,
            List<ModelValidationResult.Finding> findings) {
        Set<Long> visited = new HashSet<>();
        for (Long start : entities.keySet()) {
            if (!visited.add(start)) {
                continue;
            }
            Deque<Long> stack = new ArrayDeque<>();
            Deque<Long> parents = new ArrayDeque<>();
            stack.push(start);
            parents.push(-1L);
            while (!stack.isEmpty()) {
                long current = stack.pop();
                long parent = parents.pop();
                for (Long next : graph.getOrDefault(current, Set.of())) {
                    if (next == parent) {
                        continue;
                    }
                    if (visited.contains(next)) {
                        findings.add(ModelValidationResult.Finding.error("CYCLIC_RELATION",
                                "模型包含环路: " + entities.get(current).name() + " → " + entities.get(next).name(),
                                current, null));
                        continue;
                    }
                    visited.add(next);
                    stack.push(next);
                    parents.push(current);
                }
            }
        }
    }

    private static Set<Long> reachable(Set<Long> starts, Map<Long, Set<Long>> graph) {
        Set<Long> reached = new HashSet<>();
        Deque<Long> queue = new ArrayDeque<>(starts);
        while (!queue.isEmpty()) {
            Long current = queue.removeFirst();
            if (reached.add(current)) {
                graph.getOrDefault(current, Set.of()).forEach(queue::addLast);
            }
        }
        return reached;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
