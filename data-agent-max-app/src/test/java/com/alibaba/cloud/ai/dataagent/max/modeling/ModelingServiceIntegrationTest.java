/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelingServiceIntegrationTest {

    private final CurrentUser owner = new CurrentUser(2L, "owner", "Owner", "DATA_ENGINEER", "*");

    private final CurrentUser other = new CurrentUser(3L, "other", "Other", "DATA_ENGINEER", "*");

    private final CurrentUser admin = new CurrentUser(1L, "admin", "Admin", "ADMIN", "*");

    private JdbcTemplate jdbc;

    private ModelingRepository repository;

    private ModelingService service;

    @BeforeEach
    void setUp() {
        jdbc = ModelingTestSupport.jdbc("model-service");
        ModelingTestSupport.modelSchema(jdbc);
        repository = new ModelingRepository(jdbc, new ObjectMapper());
        ModelMetadataReader unused = project -> { throw new AssertionError("metadata not expected"); };
        service = new ModelingService(repository, new ModelValidator(), new ModelDdlGenerator(), unused,
                new ModelAutoDesigner());
    }

    @Test
    void crudValidationOwnershipGenerationHistoryAndDownload() {
        ModelProjectDetail created = service.createProject(new ModelingService.ProjectRequest("sales_model", "Sales",
                "KIMBALL", "editable", null, null, null), owner);
        long projectId = created.project().id();
        ModelEntity fact = service.createEntity(projectId, entityRequest(ModelingTestSupport.kimball().entities().get(0)), owner);
        ModelEntity dimension = service.createEntity(projectId, entityRequest(ModelingTestSupport.kimball().entities().get(1)), owner);
        assertThatThrownBy(() -> service.createEntity(projectId, entityRequest(ModelingTestSupport.kimball().entities().get(0)), owner))
                .isInstanceOf(ApiException.class).hasMessageContaining("已存在");
        ModelRelation relation = service.createRelation(projectId, new ModelingService.RelationRequest(fact.id(), dimension.id(),
                "REFERENCES", "MANY_TO_ONE", "customer_id=customer_id", null), owner);

        assertThat(service.validate(projectId, owner).valid()).isTrue();
        ModelGeneration h2 = service.generate(projectId, new ModelingService.GenerateRequest("H2"), owner);
        ModelGeneration postgres = service.generate(projectId, new ModelingService.GenerateRequest("POSTGRESQL"), owner);
        ModelGeneration hive = service.generate(projectId, new ModelingService.GenerateRequest("HIVE"), owner);
        assertThat(service.get(projectId, owner).generations()).extracting(ModelGeneration::id)
                .containsExactly(hive.id(), postgres.id(), h2.id());
        assertThat(service.generationForDownload(h2.id(), owner).ddl()).contains("CREATE TABLE \"fact_sales\"");
        assertThat(service.generationForDownload(h2.id(), admin).ddl()).isEqualTo(h2.ddl());
        assertThatThrownBy(() -> service.generationForDownload(h2.id(), other)).isInstanceOf(ApiException.class)
                .satisfies(exception -> assertThat(((ApiException) exception).status().value()).isEqualTo(403));
        assertThatThrownBy(() -> service.updateEntity(fact.id(), entityRequest(fact), other)).isInstanceOf(ApiException.class);
        assertThat(service.list(owner, 1, 10).total()).isEqualTo(1);
        assertThat(service.list(other, 1, 10).total()).isZero();
        assertThat(service.list(admin, 1, 10).total()).isEqualTo(1);

        service.deleteRelation(relation.id(), owner);
        assertThat(service.get(projectId, owner).relations()).isEmpty();
        service.deleteEntity(dimension.id(), owner);
        assertThat(service.get(projectId, owner).entities()).extracting(ModelEntity::id).containsExactly(fact.id());
        service.deleteProject(projectId, admin);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_generation", Long.class)).isZero();
    }

    @Test
    void failedGenerationPersistsValidationButNoSuccessHistory() {
        ModelProjectDetail created = service.createProject(new ModelingService.ProjectRequest("invalid_model", "Invalid",
                "KIMBALL", null, null, null, null), owner);
        service.createEntity(created.project().id(), entityRequest(ModelingTestSupport.kimball().entities().get(0)), owner);
        assertThatThrownBy(() -> service.generate(created.project().id(), new ModelingService.GenerateRequest("H2"), owner))
                .isInstanceOf(ApiException.class).hasMessageContaining("模型校验失败");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_generation", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM model_validation ORDER BY id DESC LIMIT 1", String.class))
                .isEqualTo("INVALID");
    }

    @Test
    void autoDesignPersistsAssumptionsAndPreservesGenerationHistory() {
        ModelMetadataReader metadata = project -> new ModelMetadataReader.SourceSnapshot(sourceTables(),
                List.of("actual test metadata"));
        service = new ModelingService(repository, new ModelValidator(), new ModelDdlGenerator(), metadata,
                new ModelAutoDesigner());
        ModelProjectDetail created = service.createProject(new ModelingService.ProjectRequest("auto_model", "Auto",
                "KIMBALL", null, 10L, "PUBLIC", null), owner);
        // Seed a generation directly to ensure auto-design does not erase historical artifacts.
        repository.insertGeneration(created.project().id(), "H2", "GENERATED", "-- previous", "[]", owner.id());
        AutoDesignResult result = service.autoDesign(created.project().id(), owner);
        assertThat(result.sourceTableCount()).isEqualTo(2);
        assertThat(result.assumptions()).contains("actual test metadata");
        assertThat(result.project().entities()).isNotEmpty();
        assertThat(result.project().generations()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT findings_json FROM model_validation WHERE status='AUTO_DESIGNED'",
                String.class)).contains("actual test metadata", "sourceTableCount");
    }

    static ModelingService.EntityRequest entityRequest(ModelEntity entity) {
        return new ModelingService.EntityRequest(entity.name(), entity.entityType(), entity.grain(), entity.fields(),
                entity.description(), entity.classification(), entity.sourceMapping());
    }

    static List<ModelMetadataReader.SourceTable> sourceTables() {
        return List.of(
                new ModelMetadataReader.SourceTable("PUBLIC", "customer", List.of(
                        new ModelMetadataReader.SourceColumn("customer_id", "BIGINT", false, true),
                        new ModelMetadataReader.SourceColumn("customer_name", "VARCHAR(100)", true, false))),
                new ModelMetadataReader.SourceTable("PUBLIC", "orders", List.of(
                        new ModelMetadataReader.SourceColumn("order_id", "BIGINT", false, true),
                        new ModelMetadataReader.SourceColumn("customer_id", "BIGINT", false, false),
                        new ModelMetadataReader.SourceColumn("amount", "DECIMAL(18,2)", false, false))));
    }
}
