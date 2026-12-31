/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelDdlGeneratorTest {

    private final ModelDdlGenerator generator = new ModelDdlGenerator();

    @Test
    void generatesDialectSpecificSafeDdl() {
        ModelProjectDetail detail = ModelingTestSupport.kimball();
        String h2 = generator.generate(detail, "H2");
        String postgres = generator.generate(detail, "POSTGRESQL");
        String hive = generator.generate(detail, "HIVE");
        assertThat(h2).contains("CREATE TABLE \"fact_sales\"", "PRIMARY KEY (\"sales_id\")", "NEVER AUTO-EXECUTED");
        assertThat(postgres).contains("DECIMAL(18,2)", "Logical relations");
        assertThat(hive).contains("CREATE TABLE `fact_sales`", "-- Logical primary key: `sales_id`")
                .doesNotContain("PRIMARY KEY (", ",\n  -- Logical primary key");
    }

    @Test
    void rejectsIdentifierAndTypeInjectionInsteadOfEscapingSql() {
        ModelProjectDetail detail = ModelingTestSupport.kimball();
        ModelEntity dangerous = new ModelEntity(9, 1, "safe_name", "DIMENSION", null,
                List.of(new ModelField("id\");DROP TABLE app_user;--", "BIGINT", false, true, false,
                        false, false, false, null)), null, null, null, null, null);
        assertThatThrownBy(() -> generator.generate(new ModelProjectDetail(detail.project(), List.of(dangerous),
                List.of(), List.of()), "H2")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> generator.sqlType("VARCHAR(20); DROP TABLE app_user", "H2"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> generator.sqlType("DECIMAL(999999,0)", "H2"))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void documentationCannotInjectNewStatements() {
        ModelProjectDetail original = ModelingTestSupport.kimball();
        ModelProject project = new ModelProject(original.project().id(), original.project().code(), "safe\nDROP TABLE x",
                original.project().methodology(), "line1\r\nDROP TABLE y", null, null, 2, "DRAFT", null, null);
        String ddl = generator.generate(new ModelProjectDetail(project, original.entities(), original.relations(), List.of()), "H2");
        assertThat(ddl).doesNotContain("safe\nDROP", "line1\r\nDROP");
        assertThat(ddl.lines().filter(line -> line.startsWith("DROP"))).isEmpty();
    }
}
