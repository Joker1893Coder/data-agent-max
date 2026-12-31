/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.query.QueryGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/** Extracts table metadata only through QueryGuard; this class has no JDBC/execution dependency. */
@Component
public class TaskLineageParser {

    private final ObjectMapper objectMapper;

    private final QueryGuard queryGuard;

    public TaskLineageParser(ObjectMapper objectMapper, QueryGuard queryGuard) {
        this.objectMapper = objectMapper;
        this.queryGuard = queryGuard;
    }

    public TaskLineage parse(long taskId, String taskKey, String taskType, String definitionJson) {
        if (!"SQL".equalsIgnoreCase(taskType)) {
            return new TaskLineage(taskId, taskKey, taskType, List.of(), List.of(), false);
        }
        if (definitionJson == null || definitionJson.isBlank()) {
            throw ApiException.badRequest("SQL 任务必须提供 definition.sql");
        }
        String sql;
        try {
            JsonNode definition = objectMapper.readTree(definitionJson);
            JsonNode value = definition == null ? null : definition.get("sql");
            if (value == null || !value.isTextual() || value.textValue().isBlank()) {
                throw ApiException.badRequest("SQL 任务必须提供 definition.sql");
            }
            sql = value.textValue();
        }
        catch (JsonProcessingException exception) {
            throw ApiException.badRequest("任务 definition 必须是有效 JSON");
        }
        QueryGuard.Inspection inspection = queryGuard.inspect(sql);
        List<String> tables = inspection.tables().stream().sorted().toList();
        return new TaskLineage(taskId, taskKey, taskType, tables, inspection.risks(), true);
    }

    /** Validate at write time as well as when the lineage endpoint is opened. */
    public void validate(String taskType, String definitionJson) {
        parse(0L, "validation", taskType, definitionJson);
    }

    public record TaskLineage(long taskId, String taskKey, String taskType, List<String> sourceTables,
            List<String> risks, boolean queryGuardAccepted) {
        public TaskLineage {
            sourceTables = List.copyOf(sourceTables);
            risks = List.copyOf(risks);
        }
    }
}
