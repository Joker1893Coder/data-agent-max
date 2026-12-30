/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.util.List;

/**
 * Immutable, serializable analysis built exclusively from a persisted agent task.
 * Null cells in query tables are retained because SQL NULL is evidence too.
 */
public record AnalysisNarrative(String taskId, String title, String question, String domainCode, String taskStatus,
        String generatedAt, String taskSummary, Double confidence, String summary, List<Finding> findings,
        List<DimensionContribution> dimensionContributions, List<String> suggestions, List<String> limitations,
        List<Evidence> evidence, List<QueryTable> tables) {

    public AnalysisNarrative {
        findings = List.copyOf(findings);
        dimensionContributions = List.copyOf(dimensionContributions);
        suggestions = List.copyOf(suggestions);
        limitations = List.copyOf(limitations);
        evidence = List.copyOf(evidence);
        tables = List.copyOf(tables);
    }

    public record Finding(long stepId, int sequenceNo, String stepType, String title, String statement,
            String traceId) {
    }

    public record DimensionContribution(String dimension, String metric, double value, Double sharePercent,
            long stepId, String traceId) {
    }

    public record Evidence(long stepId, int sequenceNo, String stepType, String title, String status, String traceId,
            String sql, String outputExcerpt, String errorMessage, List<String> links,
            List<DocumentCitation> documentCitations) {

        public Evidence {
            links = List.copyOf(links);
            documentCitations = List.copyOf(documentCitations);
        }
    }

    public record DocumentCitation(String documentId, String chunkId, String source, String excerpt) {
    }

    public record QueryTable(long stepId, int sequenceNo, String stepType, String title, String traceId, String sql,
            List<String> columns, List<List<Object>> rows, int sourceRowCount, boolean truncated) {

        public QueryTable {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }
    }
}
