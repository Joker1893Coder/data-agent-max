/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

public record ModelValidationResult(long projectId, String status, List<Finding> findings) {

    public ModelValidationResult {
        findings = List.copyOf(findings);
    }

    public boolean valid() {
        return findings.stream().noneMatch(finding -> "ERROR".equals(finding.severity()));
    }

    public record Finding(String severity, String code, String message, Long entityId, Long relationId) {
        public static Finding error(String code, String message) {
            return new Finding("ERROR", code, message, null, null);
        }

        public static Finding error(String code, String message, Long entityId, Long relationId) {
            return new Finding("ERROR", code, message, entityId, relationId);
        }

        public static Finding warning(String code, String message, Long entityId) {
            return new Finding("WARN", code, message, entityId, null);
        }
    }
}
