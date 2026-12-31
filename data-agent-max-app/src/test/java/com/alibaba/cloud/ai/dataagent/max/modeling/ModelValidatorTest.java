/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModelValidatorTest {

    private final ModelValidator validator = new ModelValidator();

    @Test
    void acceptsAllThreeMethods() {
        assertThat(validator.validate(ModelingTestSupport.kimball()).valid()).isTrue();
        assertThat(validator.validate(ModelingTestSupport.snowflake()).valid()).isTrue();
        assertThat(validator.validate(ModelingTestSupport.dataVault()).valid()).isTrue();
    }

    @Test
    void rejectsIncompleteKimballFactAndDuplicateFields() {
        ModelProjectDetail original = ModelingTestSupport.kimball();
        ModelEntity fact = original.entities().get(0);
        ModelEntity invalid = new ModelEntity(fact.id(), fact.projectId(), fact.name(), fact.entityType(), "",
                List.of(ModelingTestSupport.field("sales_id", "BIGINT", true),
                        ModelingTestSupport.field("sales_id", "BIGINT", true)), null, null, null, null, null);
        ModelValidationResult result = validator.validate(new ModelProjectDetail(original.project(),
                List.of(invalid, original.entities().get(1)), original.relations(), List.of()));
        assertThat(result.findings()).extracting(ModelValidationResult.Finding::code)
                .contains("MISSING_GRAIN", "MISSING_MEASURE", "DUPLICATE_NAME", "INVALID_JOIN_KEY");
    }

    @Test
    void rejectsDataVaultMissingRecordSourceAndInvalidReference() {
        ModelProjectDetail original = ModelingTestSupport.dataVault();
        List<ModelEntity> entities = new ArrayList<>(original.entities());
        ModelEntity sat = entities.get(3);
        entities.set(3, new ModelEntity(sat.id(), sat.projectId(), sat.name(), sat.entityType(), sat.grain(),
                sat.fields().stream().filter(field -> !field.recordSource()).toList(), null, null, null, null, null));
        ModelValidationResult result = validator.validate(new ModelProjectDetail(original.project(), entities,
                List.of(original.relations().get(2)), List.of()));
        assertThat(result.findings()).extracting(ModelValidationResult.Finding::code)
                .contains("INVALID_RECORD_SOURCE", "ORPHAN_ENTITY");
    }

    @Test
    void detectsOrphansAndCycles() {
        ModelProjectDetail original = ModelingTestSupport.snowflake();
        List<ModelRelation> relations = new ArrayList<>(original.relations());
        relations.add(ModelingTestSupport.relation(3, 2, 3, 1, "city_id=city_id"));
        ModelEntity orphan = ModelingTestSupport.entity(4, 2, "dim_orphan", "DIMENSION",
                List.of(ModelingTestSupport.field("orphan_id", "BIGINT", true)));
        List<ModelEntity> entities = new ArrayList<>(original.entities());
        entities.add(orphan);
        ModelValidationResult result = validator.validate(new ModelProjectDetail(original.project(), entities, relations, List.of()));
        assertThat(result.findings()).extracting(ModelValidationResult.Finding::code)
                .contains("CYCLIC_RELATION", "ORPHAN_ENTITY");
    }

    @Test
    void snowflakeRequiresEveryNormalizationLevelToReachFact() {
        ModelProjectDetail original = ModelingTestSupport.snowflake();
        ModelValidationResult result = validator.validate(new ModelProjectDetail(original.project(), original.entities(),
                List.of(original.relations().get(1)), List.of()));
        assertThat(result.findings()).extracting(ModelValidationResult.Finding::code)
                .contains("INVALID_NORMALIZATION_HIERARCHY", "ORPHAN_ENTITY");
    }
}
