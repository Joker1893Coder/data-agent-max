/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.springframework.stereotype.Component;

/** Produces deterministic DDL text only. This class has no JDBC execution dependency. */
@Component
public class ModelDdlGenerator {

    private static final Pattern SIZED = Pattern.compile("(?i)(VARCHAR|CHAR|VARBINARY)\\s*\\(\\s*(\\d+)\\s*\\)");

    private static final Pattern DECIMAL = Pattern.compile(
            "(?i)(DECIMAL|NUMERIC)(?:\\s*\\(\\s*(\\d+)\\s*(?:,\\s*(\\d+)\\s*)?\\))?");

    private static final List<String> SIMPLE_TYPES = List.of("STRING", "TEXT", "TINYINT", "SMALLINT", "INT",
            "INTEGER", "BIGINT", "FLOAT", "DOUBLE", "REAL", "BOOLEAN", "DATE", "TIMESTAMP", "TIME", "BINARY");

    public String generate(ModelProjectDetail detail, String dialect) {
        String checkedDialect = ModelIdentifiers.enumValue(dialect, "DDL 方言", "H2", "POSTGRESQL", "HIVE");
        StringBuilder ddl = new StringBuilder();
        ddl.append("-- Data Agent Max v5 generated DDL; NEVER AUTO-EXECUTED.\n");
        ddl.append("-- Project: ").append(comment(detail.project().code())).append(" / ")
                .append(comment(detail.project().name())).append('\n');
        ddl.append("-- Methodology: ").append(comment(detail.project().methodology()))
                .append("; Dialect: ").append(checkedDialect).append('\n');
        if (detail.project().description() != null) {
            ddl.append("-- Description: ").append(comment(detail.project().description())).append('\n');
        }
        ddl.append('\n');
        for (ModelEntity entity : detail.entities()) {
            createTable(ddl, entity, checkedDialect);
        }
        if (!detail.relations().isEmpty()) {
            ddl.append("-- Logical relations (documentation only; no statements executed):\n");
            for (ModelRelation relation : detail.relations()) {
                ModelEntity source = entity(detail, relation.sourceEntityId());
                ModelEntity target = entity(detail, relation.targetEntityId());
                ModelIdentifiers.identifier(source.name(), "关系来源实体");
                ModelIdentifiers.identifier(target.name(), "关系目标实体");
                ddl.append("-- ").append(comment(source.name())).append(" -> ").append(comment(target.name()))
                        .append(" [").append(comment(relation.relationType())).append("] ON ")
                        .append(comment(relation.joinKeys())).append('\n');
            }
        }
        return ddl.toString();
    }

    private void createTable(StringBuilder ddl, ModelEntity entity, String dialect) {
        String table = ModelIdentifiers.identifier(entity.name(), "实体名");
        ddl.append("-- Entity type: ").append(comment(entity.entityType()));
        if (entity.classification() != null) {
            ddl.append("; Classification: ").append(comment(entity.classification()));
        }
        ddl.append('\n');
        if (entity.description() != null) {
            ddl.append("-- ").append(comment(entity.description())).append('\n');
        }
        if (entity.grain() != null) {
            ddl.append("-- Grain: ").append(comment(entity.grain())).append('\n');
        }
        if (entity.sourceMapping() != null) {
            ddl.append("-- Source mapping: ").append(comment(entity.sourceMapping())).append('\n');
        }
        ddl.append("CREATE TABLE ").append(quote(table, dialect)).append(" (\n");
        for (int i = 0; i < entity.fields().size(); i++) {
            ModelField field = entity.fields().get(i);
            String column = ModelIdentifiers.identifier(field.name(), "字段名");
            ddl.append("  ").append(quote(column, dialect)).append(' ')
                    .append(sqlType(field.type(), dialect));
            if (field.pk() || !field.isNullable()) {
                ddl.append(" NOT NULL");
            }
            if (i < entity.fields().size() - 1 || (hasPrimaryKey(entity) && !"HIVE".equals(dialect))) {
                ddl.append(',');
            }
            ddl.append(" -- ").append(logicalAttributes(field)).append('\n');
        }
        if (hasPrimaryKey(entity)) {
            ddl.append("  ");
            if (!"HIVE".equals(dialect)) {
                ddl.append("PRIMARY KEY (");
            }
            else {
                // Hive versions differ in constraint support; retain a harmless logical-key comment.
                ddl.append("\n  ");
                ddl.append("-- Logical primary key: ");
            }
            ddl.append(entity.fields().stream().filter(ModelField::pk).map(ModelField::name)
                    .map(name -> quote(ModelIdentifiers.identifier(name, "主键字段"), dialect))
                    .reduce((left, right) -> left + ", " + right).orElseThrow());
            if (!"HIVE".equals(dialect)) {
                ddl.append(')');
            }
        }
        ddl.append("\n);\n\n");
    }

    private static String logicalAttributes(ModelField field) {
        StringBuilder attributes = new StringBuilder();
        append(attributes, field.businessKey(), "businessKey");
        append(attributes, field.hashKey(), "hashKey");
        append(attributes, field.loadTimestamp(), "loadTimestamp");
        append(attributes, field.recordSource(), "recordSource");
        if (field.description() != null) {
            append(attributes, true, comment(field.description()));
        }
        return attributes.isEmpty() ? "column" : attributes.toString();
    }

    private static void append(StringBuilder target, boolean condition, String value) {
        if (!condition) {
            return;
        }
        if (!target.isEmpty()) {
            target.append(", ");
        }
        target.append(value);
    }

    /** Strict type allow-list. No caller-provided SQL type text is copied verbatim. */
    public String sqlType(String input, String dialect) {
        String checkedDialect = ModelIdentifiers.enumValue(dialect, "DDL 方言", "H2", "POSTGRESQL", "HIVE");
        String type = input == null ? "" : input.trim().toUpperCase(Locale.ROOT);
        Matcher sized = SIZED.matcher(type);
        if (sized.matches()) {
            int length = positive(sized.group(2), "字段长度", 65535);
            String base = sized.group(1).toUpperCase(Locale.ROOT);
            if ("HIVE".equals(checkedDialect) && "VARBINARY".equals(base)) {
                return "BINARY";
            }
            return base + "(" + length + ")";
        }
        Matcher decimal = DECIMAL.matcher(type);
        if (decimal.matches()) {
            int precision = decimal.group(2) == null ? 38 : positive(decimal.group(2), "数值精度", 1000);
            int scale = decimal.group(3) == null ? 0 : nonNegative(decimal.group(3), "数值小数位", precision);
            String base = "HIVE".equals(checkedDialect) ? "DECIMAL" : decimal.group(1).toUpperCase(Locale.ROOT);
            return base + "(" + precision + "," + scale + ")";
        }
        if (!SIMPLE_TYPES.contains(type)) {
            throw ApiException.badRequest("字段类型不在安全白名单: " + input);
        }
        if ("HIVE".equals(checkedDialect)) {
            return switch (type) {
                case "TEXT" -> "STRING";
                case "INTEGER", "REAL" -> "INTEGER".equals(type) ? "INT" : "FLOAT";
                case "TIME" -> "STRING";
                default -> type;
            };
        }
        if ("POSTGRESQL".equals(checkedDialect)) {
            return switch (type) {
                case "STRING", "TEXT" -> "TEXT";
                case "DOUBLE" -> "DOUBLE PRECISION";
                case "BINARY" -> "BYTEA";
                default -> type;
            };
        }
        return switch (type) {
            case "STRING" -> "VARCHAR(1000)";
            case "TEXT" -> "CLOB";
            case "BINARY" -> "VARBINARY(1000)";
            default -> type;
        };
    }

    private static ModelEntity entity(ModelProjectDetail detail, long id) {
        return detail.entities().stream().filter(entity -> entity.id() == id).findFirst()
                .orElseThrow(() -> ApiException.badRequest("关系引用了不存在的实体: " + id));
    }

    private static boolean hasPrimaryKey(ModelEntity entity) {
        return entity.fields().stream().anyMatch(ModelField::pk);
    }

    private static String quote(String identifier, String dialect) {
        return "HIVE".equals(dialect) ? "`" + identifier + "`" : "\"" + identifier + "\"";
    }

    private static String comment(String input) {
        if (input == null) {
            return "";
        }
        return input.replace('\r', ' ').replace('\n', ' ').replace("\u2028", " ").replace("\u2029", " ");
    }

    private static int positive(String input, String label, int maximum) {
        int value = nonNegative(input, label, maximum);
        if (value == 0) {
            throw ApiException.badRequest(label + "必须大于 0");
        }
        return value;
    }

    private static int nonNegative(String input, String label, int maximum) {
        try {
            int value = Integer.parseInt(input);
            if (value < 0 || value > maximum) {
                throw ApiException.badRequest(label + "超出允许范围");
            }
            return value;
        }
        catch (NumberFormatException exception) {
            throw ApiException.badRequest(label + "格式无效");
        }
    }
}
