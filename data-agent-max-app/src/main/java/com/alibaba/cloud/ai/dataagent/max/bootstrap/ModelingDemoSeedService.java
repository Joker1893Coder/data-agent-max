/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.sql.PreparedStatement;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.modeling.ModelDdlGenerator;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelEntity;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelField;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelProject;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelProjectDetail;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelRelation;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelValidationResult;
import com.alibaba.cloud.ai.dataagent.max.modeling.ModelValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Three editable, explicitly labelled DEMO models. Existing human edits are never overwritten. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE - 9)
public class ModelingDemoSeedService implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final ModelValidator validator = new ModelValidator();

    private final ModelDdlGenerator generator = new ModelDdlGenerator();

    public ModelingDemoSeedService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Long owner = jdbc.query("SELECT id FROM app_user WHERE username='admin'",
                result -> result.next() ? result.getLong(1) : null);
        if (owner == null) {
            return;
        }
        try {
            seedKimball(owner);
            seedSnowflake(owner);
            seedDataVault(owner);
        }
        catch (Exception exception) {
            throw new IllegalStateException("初始化 modeling DEMO 失败", exception);
        }
    }

    private void seedKimball(long owner) throws Exception {
        if (exists("DEMO_KIMBALL_SALES")) {
            return;
        }
        long project = project("DEMO_KIMBALL_SALES", "DEMO Kimball 销售星型模型", "KIMBALL",
                "可编辑演示：订单事实与客户、商品维度（非真实业务模型）", owner);
        long fact = entity(project, "fact_sales", "FACT", "每个销售订单商品行一行", List.of(
                field("sales_id", "BIGINT", false, true, false),
                field("customer_id", "BIGINT", false, false, false),
                field("product_id", "BIGINT", false, false, false),
                field("order_date", "DATE", false, false, false),
                field("net_amount", "DECIMAL(18,2)", false, false, false),
                field("quantity", "INT", false, false, false)), "DEMO 销售事实", "PUBLIC", "DEMO.sales_order");
        long customer = entity(project, "dim_customer", "DIMENSION", "每个客户一行", List.of(
                field("customer_id", "BIGINT", false, true, true),
                field("customer_name", "VARCHAR(120)", true, false, false),
                field("segment", "VARCHAR(40)", true, false, false)), "DEMO 客户维度", "INTERNAL", "DEMO.customer");
        long product = entity(project, "dim_product", "DIMENSION", "每个商品一行", List.of(
                field("product_id", "BIGINT", false, true, true),
                field("product_name", "VARCHAR(160)", true, false, false),
                field("category", "VARCHAR(80)", true, false, false)), "DEMO 商品维度", "PUBLIC", "DEMO.product");
        relation(project, fact, customer, "REFERENCES", "customer_id=customer_id");
        relation(project, fact, product, "REFERENCES", "product_id=product_id");
        generated(project, "H2", owner);
    }

    private void seedSnowflake(long owner) throws Exception {
        if (exists("DEMO_SNOWFLAKE_GEO")) {
            return;
        }
        long project = project("DEMO_SNOWFLAKE_GEO", "DEMO Snowflake 地域层级", "SNOWFLAKE",
                "可编辑演示：订单 → 客户 → 城市 → 区域的规范化层级", owner);
        long fact = entity(project, "fact_orders", "FACT", "每个订单一行", List.of(
                field("order_id", "BIGINT", false, true, false),
                field("customer_id", "BIGINT", false, false, false),
                field("net_amount", "DECIMAL(18,2)", false, false, false)), "DEMO 订单事实", "INTERNAL", "DEMO.orders");
        long customer = entity(project, "dim_customer", "DIMENSION", "每个客户一行", List.of(
                field("customer_id", "BIGINT", false, true, true),
                field("city_id", "BIGINT", false, false, false),
                field("customer_name", "VARCHAR(120)", true, false, false)), "DEMO 客户维度", "INTERNAL", "DEMO.customer");
        long city = entity(project, "norm_city", "NORMALIZED", "每个城市一行", List.of(
                field("city_id", "BIGINT", false, true, true),
                field("region_id", "BIGINT", false, false, false),
                field("city_name", "VARCHAR(100)", true, false, false)), "DEMO 规范化城市", "PUBLIC", "DEMO.city");
        long region = entity(project, "norm_region", "NORMALIZED", "每个区域一行", List.of(
                field("region_id", "BIGINT", false, true, true),
                field("region_name", "VARCHAR(100)", true, false, false)), "DEMO 规范化区域", "PUBLIC", "DEMO.region");
        relation(project, fact, customer, "REFERENCES", "customer_id=customer_id");
        relation(project, customer, city, "NORMALIZES", "city_id=city_id");
        relation(project, city, region, "NORMALIZES", "region_id=region_id");
        generated(project, "POSTGRESQL", owner);
    }

    private void seedDataVault(long owner) throws Exception {
        if (exists("DEMO_DATA_VAULT_SALES")) {
            return;
        }
        long project = project("DEMO_DATA_VAULT_SALES", "DEMO Data Vault 销售关系", "DATA_VAULT",
                "可编辑演示：客户/订单 HUB、关系 LINK 及描述 SATELLITE", owner);
        List<ModelField> customerHubFields = vaultFields("customer_hash_key");
        customerHubFields.add(1, new ModelField("customer_code", "VARCHAR(40)", false, false, true,
                false, false, false, "客户业务键"));
        long customer = entity(project, "hub_customer", "HUB", "每个客户业务键一行", customerHubFields,
                "DEMO 客户 HUB", "INTERNAL", "DEMO.customer");
        List<ModelField> orderHubFields = vaultFields("order_hash_key");
        orderHubFields.add(1, new ModelField("order_no", "VARCHAR(40)", false, false, true,
                false, false, false, "订单业务键"));
        long order = entity(project, "hub_order", "HUB", "每个订单业务键一行", orderHubFields,
                "DEMO 订单 HUB", "INTERNAL", "DEMO.orders");
        List<ModelField> linkFields = new java.util.ArrayList<>();
        linkFields.add(new ModelField("customer_order_hash_key", "STRING", false, true, false,
                true, false, false, "客户关系逻辑哈希键"));
        linkFields.add(new ModelField("customer_hash_key", "STRING", false, false, true,
                true, false, false, "客户 HUB 引用"));
        linkFields.add(new ModelField("order_hash_key", "STRING", false, false, true,
                true, false, false, "订单 HUB 引用"));
        linkFields.addAll(auditFields());
        long link = entity(project, "link_customer_order", "LINK", "每个客户订单关系一行", linkFields,
                "DEMO 客户订单 LINK", "INTERNAL", "DEMO.customer_order");
        long customerSat = satellite(project, "sat_customer", "customer_hash_key", "customer_name",
                "VARCHAR(120)", "DEMO 客户描述 SATELLITE");
        long orderSat = satellite(project, "sat_order", "order_hash_key", "order_status",
                "VARCHAR(40)", "DEMO 订单描述 SATELLITE");
        relation(project, customerSat, customer, "DESCRIBES", "customer_hash_key=customer_hash_key");
        relation(project, orderSat, order, "DESCRIBES", "order_hash_key=order_hash_key");
        relation(project, link, customer, "REFERENCES", "customer_hash_key=customer_hash_key");
        relation(project, link, order, "REFERENCES", "order_hash_key=order_hash_key");
        generated(project, "HIVE", owner);
    }

    private long satellite(long project, String name, String hashName, String attribute, String type,
            String description) throws Exception {
        List<ModelField> fields = vaultFields(hashName);
        fields.add(1, new ModelField(attribute, type, true, false, false, false, false, false, "DEMO 描述属性"));
        return entity(project, name, "SATELLITE", "每个父键每次变化一行", fields, description,
                "INTERNAL", "DEMO.source");
    }

    private static List<ModelField> vaultFields(String hashName) {
        List<ModelField> fields = new java.util.ArrayList<>();
        fields.add(new ModelField(hashName, "STRING", false, true, false, true, false, false, "逻辑哈希键"));
        fields.addAll(auditFields());
        return fields;
    }

    private static List<ModelField> auditFields() {
        return new java.util.ArrayList<>(List.of(
                new ModelField("load_timestamp", "TIMESTAMP", false, false, false, false, true, false, "加载时间"),
                new ModelField("record_source", "VARCHAR(128)", false, false, false, false, false, true, "记录来源")));
    }

    private static ModelField field(String name, String type, boolean nullable, boolean pk, boolean businessKey) {
        return new ModelField(name, type, nullable, pk, businessKey, false, false, false, null);
    }

    private long project(String code, String name, String methodology, String description, long owner) {
        return insert("INSERT INTO model_project(code,name,methodology,description,owner_id,status) "
                + "VALUES(?,?,?,?,?,'DRAFT')", code, name, methodology, description, owner);
    }

    private long entity(long project, String name, String type, String grain, List<ModelField> fields,
            String description, String classification, String sourceMapping) throws Exception {
        return insert("INSERT INTO model_entity(project_id,name,entity_type,grain,fields_json,description,classification,"
                + "source_mapping) VALUES(?,?,?,?,?,?,?,?)", project, name, type, grain,
                objectMapper.writeValueAsString(fields), description, classification, sourceMapping);
    }

    private void relation(long project, long source, long target, String type, String joinKeys) {
        jdbc.update("INSERT INTO model_relation(project_id,source_entity_id,target_entity_id,relation_type,cardinality,"
                + "join_keys,description) VALUES(?,?,?,?,'MANY_TO_ONE',?,'DEMO 可编辑逻辑关系')",
                project, source, target, type, joinKeys);
    }

    private void generated(long projectId, String dialect, long owner) throws Exception {
        ModelProject project = jdbc.queryForObject("SELECT id,code,name,methodology,description,source_datasource_id,"
                + "source_schema,owner_id,status,created_at,updated_at FROM model_project WHERE id=?", (result, row) ->
                new ModelProject(result.getLong("id"), result.getString("code"), result.getString("name"),
                        result.getString("methodology"), result.getString("description"),
                        result.getObject("source_datasource_id", Long.class), result.getString("source_schema"),
                        result.getLong("owner_id"), result.getString("status"),
                        result.getTimestamp("created_at").toLocalDateTime(), result.getTimestamp("updated_at").toLocalDateTime()),
                projectId);
        ModelProjectDetail detail = new ModelProjectDetail(project,
                jdbc.query("SELECT id,project_id,name,entity_type,grain,fields_json,description,classification,source_mapping,"
                        + "created_at,updated_at FROM model_entity WHERE project_id=? ORDER BY id", (result, row) ->
                        new ModelEntity(result.getLong("id"), result.getLong("project_id"), result.getString("name"),
                                result.getString("entity_type"), result.getString("grain"),
                                fields(result.getString("fields_json")),
                                result.getString("description"), result.getString("classification"),
                                result.getString("source_mapping"), result.getTimestamp("created_at").toLocalDateTime(),
                                result.getTimestamp("updated_at").toLocalDateTime()), projectId),
                jdbc.query("SELECT id,project_id,source_entity_id,target_entity_id,relation_type,cardinality,join_keys,"
                        + "description,created_at FROM model_relation WHERE project_id=? ORDER BY id", (result, row) ->
                        new ModelRelation(result.getLong("id"), result.getLong("project_id"),
                                result.getLong("source_entity_id"), result.getLong("target_entity_id"),
                                result.getString("relation_type"), result.getString("cardinality"),
                                result.getString("join_keys"), result.getString("description"),
                                result.getTimestamp("created_at").toLocalDateTime()), projectId), List.of());
        ModelValidationResult validation = validator.validate(detail);
        if (!validation.valid()) {
            throw new IllegalStateException("DEMO 模型校验失败: " + validation.findings());
        }
        String ddl = generator.generate(detail, dialect);
        insert("INSERT INTO model_generation(project_id,dialect,status,ddl,validation_json,created_by) "
                + "VALUES(?,?,'GENERATED',?,?,?)", projectId, dialect, ddl,
                objectMapper.writeValueAsString(validation.findings()), owner);
        jdbc.update("INSERT INTO model_validation(project_id,status,findings_json) VALUES(?,'VALID',?)",
                projectId, objectMapper.writeValueAsString(validation.findings()));
    }

    private boolean exists(String code) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM model_project WHERE code=?", Long.class, code);
        return count != null && count > 0;
    }

    private List<ModelField> fields(String json) {
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() { });
        }
        catch (Exception exception) {
            throw new IllegalStateException("DEMO 字段 JSON 无法读取", exception);
        }
    }

    private long insert(String sql, Object... arguments) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[] { "id" });
            for (int i = 0; i < arguments.length; i++) {
                statement.setObject(i + 1, arguments[i]);
            }
            return statement;
        }, keys);
        if (keys.getKey() == null) {
            throw new IllegalStateException("DEMO 记录未返回 ID");
        }
        return keys.getKey().longValue();
    }
}
