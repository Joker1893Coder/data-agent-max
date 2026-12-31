/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.modeling.ModelMetadataReader.SourceColumn;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelMetadataReader.SourceSnapshot;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelMetadataReader.SourceTable;
import org.springframework.stereotype.Component;

/** Conservative deterministic transformations from actual source metadata to editable model drafts. */
@Component
public class ModelAutoDesigner {

    public Design design(ModelProject project, SourceSnapshot snapshot) {
        return switch (project.methodology()) {
            case "KIMBALL" -> dimensional(project, snapshot, false);
            case "SNOWFLAKE" -> dimensional(project, snapshot, true);
            case "DATA_VAULT" -> dataVault(project, snapshot);
            default -> throw new IllegalArgumentException("不支持的建模方法: " + project.methodology());
        };
    }

    private Design dimensional(ModelProject project, SourceSnapshot snapshot, boolean snowflake) {
        List<ModelEntity> entities = new ArrayList<>();
        List<ModelRelation> relations = new ArrayList<>();
        List<String> assumptions = new ArrayList<>(snapshot.assumptions());
        assumptions.add("FACT/DIMENSION/NORMALIZED 分类仅依据表名、数值字段及键命名推断，需领域负责人确认");
        assumptions.add("自动设计不会检查来源数据唯一性、连接基数或业务粒度，生成前必须复核");
        Map<String, ModelEntity> byTable = new LinkedHashMap<>();
        Map<String, SourceTable> sources = new LinkedHashMap<>();
        long nextId = 1;
        Set<String> normalizedTargets = snowflake ? normalizedTargets(snapshot.tables()) : Set.of();
        for (SourceTable table : snapshot.tables()) {
            boolean fact = isFact(table);
            String type = fact ? "FACT" : snowflake && normalizedTargets.contains(table.name()) ? "NORMALIZED" : "DIMENSION";
            List<SourceColumn> keys = keys(table);
            List<ModelField> fields = new ArrayList<>();
            for (SourceColumn column : table.columns()) {
                boolean key = keys.stream().anyMatch(candidate -> candidate.name().equalsIgnoreCase(column.name()));
                fields.add(new ModelField(column.name(), column.type(), column.nullable() && !key, key,
                        !fact && key, false, false, false, null));
            }
            String grain = fact ? "推断粒度：每行代表 " + table.name() + " 的一个业务事件，待确认" : null;
            ModelEntity entity = new ModelEntity(nextId++, project.id(), table.name(), type, grain, fields,
                    "由真实来源元数据自动推断，分类和粒度待复核", "AUTO_DESIGNED",
                    sourceMapping(table), null, null);
            entities.add(entity);
            byTable.put(table.name(), entity);
            sources.put(table.name(), table);
        }
        long relationId = 1;
        for (ModelEntity source : entities) {
            SourceTable sourceTable = sources.get(source.name());
            for (ModelEntity target : entities) {
                if (source.id() == target.id() || "FACT".equals(target.entityType())) {
                    continue;
                }
                if (snowflake && "NORMALIZED".equals(source.entityType())) {
                    continue;
                }
                if (!snowflake && !"FACT".equals(source.entityType())) {
                    continue;
                }
                SourceTable targetTable = sources.get(target.name());
                InferredJoin join = inferJoin(sourceTable, targetTable);
                if (join == null) {
                    continue;
                }
                relations.add(new ModelRelation(relationId++, project.id(), source.id(), target.id(),
                        snowflake && "DIMENSION".equals(source.entityType()) ? "NORMALIZES" : "REFERENCES",
                        "MANY_TO_ONE", join.sourceColumn() + "=" + join.targetColumn(),
                        "依据同名列和候选键自动推断，需验证连接基数", null));
            }
        }
        if (relations.isEmpty()) {
            assumptions.add("未发现足够键证据来推断关系；未伪造连接，请人工编辑关系后再生成");
        }
        return new Design(entities, relations, assumptions, snapshot.tables().size());
    }

    private Design dataVault(ModelProject project, SourceSnapshot snapshot) {
        List<ModelEntity> entities = new ArrayList<>();
        List<ModelRelation> relations = new ArrayList<>();
        List<String> assumptions = new ArrayList<>(snapshot.assumptions());
        assumptions.add("HUB 业务键优先取 JDBC 主键，其次按 id/code/_id 命名推断；未验证业务唯一性");
        assumptions.add("hashKey 为逻辑占位字段，未选择具体哈希算法；loadTimestamp/recordSource 为建议审计字段");
        assumptions.add("仅为存在跨表键证据的来源表创建 LINK，未推断多对多业务语义");
        Map<String, ModelEntity> hubs = new HashMap<>();
        Map<String, SourceTable> sources = new LinkedHashMap<>();
        Map<String, String> hashNames = new HashMap<>();
        long nextId = 1;
        long relationId = 1;
        for (SourceTable table : snapshot.tables()) {
            sources.put(table.name(), table);
            String hashName = table.name().toLowerCase(Locale.ROOT) + "_hash_key";
            hashName = safeName(hashName);
            hashNames.put(table.name(), hashName);
            List<SourceColumn> keys = keys(table);
            if (!table.columns().stream().anyMatch(SourceColumn::primaryKey)) {
                assumptions.add(table.name() + " 未读取到主键，候选 businessKey 为 "
                        + keys.stream().map(SourceColumn::name).reduce((a, b) -> a + "," + b).orElse("无"));
            }
            List<ModelField> hubFields = new ArrayList<>();
            hubFields.add(new ModelField(hashName, "STRING", false, true, false, true, false, false,
                    "逻辑哈希键，算法待选择"));
            for (SourceColumn key : keys) {
                hubFields.add(new ModelField(key.name(), key.type(), false, false, true, false, false, false,
                        "来源候选业务键"));
            }
            hubFields.add(loadTimestamp());
            hubFields.add(recordSource());
            ModelEntity hub = new ModelEntity(nextId++, project.id(), safeName("hub_" + table.name()), "HUB",
                    "每个业务键一行（待验证）", hubFields, "由真实来源表生成的 HUB 草稿", "AUTO_DESIGNED",
                    sourceMapping(table), null, null);
            entities.add(hub);
            hubs.put(table.name(), hub);

            List<ModelField> satelliteFields = new ArrayList<>();
            satelliteFields.add(new ModelField(hashName, "STRING", false, true, false, true, false, false,
                    "父 HUB 的逻辑哈希键"));
            for (SourceColumn column : table.columns()) {
                if (keys.stream().noneMatch(key -> key.name().equalsIgnoreCase(column.name()))) {
                    satelliteFields.add(new ModelField(column.name(), column.type(), column.nullable(), false,
                            false, false, false, false, "来源描述属性"));
                }
            }
            satelliteFields.add(loadTimestamp());
            satelliteFields.add(recordSource());
            ModelEntity satellite = new ModelEntity(nextId++, project.id(), safeName("sat_" + table.name()),
                    "SATELLITE", "每个父键每次变化一行（待确认）", satelliteFields,
                    "由真实来源描述列生成的 SATELLITE 草稿", "AUTO_DESIGNED", sourceMapping(table), null, null);
            entities.add(satellite);
            relations.add(new ModelRelation(relationId++, project.id(), satellite.id(), hub.id(), "DESCRIBES",
                    "MANY_TO_ONE", hashName + "=" + hashName, "SATELLITE 到父 HUB", null));
        }
        for (SourceTable source : snapshot.tables()) {
            for (SourceTable target : snapshot.tables()) {
                if (source.name().equals(target.name())) {
                    continue;
                }
                InferredJoin join = inferJoin(source, target);
                if (join == null) {
                    continue;
                }
                ModelEntity sourceHub = hubs.get(source.name());
                ModelEntity targetHub = hubs.get(target.name());
                String sourceHash = hashNames.get(source.name());
                String targetHash = hashNames.get(target.name());
                String linkHash = safeName("link_" + source.name() + "_" + target.name() + "_hash_key");
                List<ModelField> fields = new ArrayList<>();
                fields.add(new ModelField(linkHash, "STRING", false, true, false, true, false, false,
                        "LINK 逻辑哈希键"));
                fields.add(new ModelField(sourceHash, "STRING", false, false, true, true, false, false,
                        "来源 HUB 引用"));
                if (!targetHash.equalsIgnoreCase(sourceHash)) {
                    fields.add(new ModelField(targetHash, "STRING", false, false, true, true, false, false,
                            "目标 HUB 引用"));
                }
                fields.add(loadTimestamp());
                fields.add(recordSource());
                ModelEntity link = new ModelEntity(nextId++, project.id(),
                        safeName("link_" + source.name() + "_" + target.name()), "LINK",
                        "每次业务关系一行（待确认）", fields, "根据跨表候选键生成的 LINK", "AUTO_DESIGNED",
                        sourceMapping(source) + " -> " + sourceMapping(target), null, null);
                entities.add(link);
                relations.add(new ModelRelation(relationId++, project.id(), link.id(), sourceHub.id(), "REFERENCES",
                        "MANY_TO_ONE", sourceHash + "=" + sourceHash, "LINK 到来源 HUB", null));
                relations.add(new ModelRelation(relationId++, project.id(), link.id(), targetHub.id(), "REFERENCES",
                        "MANY_TO_ONE", targetHash + "=" + targetHash, "LINK 到目标 HUB", null));
            }
        }
        return new Design(entities, relations, assumptions, snapshot.tables().size());
    }

    private static Set<String> normalizedTargets(List<SourceTable> tables) {
        Map<String, SourceTable> byName = new HashMap<>();
        tables.forEach(table -> byName.put(table.name(), table));
        Set<String> normalized = new java.util.HashSet<>();
        for (SourceTable source : tables) {
            if (isFact(source)) {
                continue;
            }
            for (SourceTable target : tables) {
                if (!source.name().equals(target.name()) && !isFact(target) && inferJoin(source, target) != null) {
                    normalized.add(target.name());
                }
            }
        }
        return normalized;
    }

    private static InferredJoin inferJoin(SourceTable source, SourceTable target) {
        for (SourceColumn targetKey : keys(target)) {
            for (SourceColumn sourceColumn : source.columns()) {
                String sourceName = sourceColumn.name().toLowerCase(Locale.ROOT);
                String targetName = targetKey.name().toLowerCase(Locale.ROOT);
                String table = target.name().toLowerCase(Locale.ROOT);
                if (sourceName.equals(targetName) && !sourceColumn.primaryKey()
                        || sourceName.equals(table + "_" + targetName)
                        || sourceName.equals(table + "_id") || sourceName.equals(table + "_key")) {
                    return new InferredJoin(sourceColumn.name(), targetKey.name());
                }
            }
        }
        return null;
    }

    private static List<SourceColumn> keys(SourceTable table) {
        List<SourceColumn> keys = table.columns().stream().filter(SourceColumn::primaryKey).toList();
        if (!keys.isEmpty()) {
            return keys;
        }
        String tableName = table.name().toLowerCase(Locale.ROOT);
        List<SourceColumn> candidates = table.columns().stream().filter(column -> {
            String name = column.name().toLowerCase(Locale.ROOT);
            return name.equals("id") || name.equals(tableName + "_id") || name.endsWith("_code")
                    || name.equals("code");
        }).limit(2).toList();
        return candidates.isEmpty() ? table.columns().subList(0, 1) : candidates;
    }

    private static boolean isFact(SourceTable table) {
        String name = table.name().toLowerCase(Locale.ROOT);
        if (name.contains("fact") || name.contains("order") || name.contains("transaction")
                || name.contains("sales") || name.contains("event")) {
            return true;
        }
        long foreignKeys = table.columns().stream().filter(column -> column.name().toLowerCase(Locale.ROOT)
                .endsWith("_id") && !column.primaryKey()).count();
        return foreignKeys >= 2;
    }

    private static ModelField loadTimestamp() {
        return new ModelField("load_timestamp", "TIMESTAMP", false, false, false, false, true, false,
                "加载时间审计字段");
    }

    private static ModelField recordSource() {
        return new ModelField("record_source", "VARCHAR(128)", false, false, false, false, false, true,
                "记录来源审计字段");
    }

    private static String sourceMapping(SourceTable table) {
        return (table.schema() == null ? "" : table.schema() + ".") + table.name();
    }

    private static String safeName(String name) {
        if (name.length() <= 128) {
            return name;
        }
        String suffix = "_" + Integer.toHexString(name.hashCode());
        return name.substring(0, 128 - suffix.length()) + suffix;
    }

    public record Design(List<ModelEntity> entities, List<ModelRelation> relations, List<String> assumptions,
            int sourceTableCount) {
        public Design {
            entities = List.copyOf(entities);
            relations = List.copyOf(relations);
            assumptions = List.copyOf(assumptions);
        }
    }

    private record InferredJoin(String sourceColumn, String targetColumn) {
    }
}
