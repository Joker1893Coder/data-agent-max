/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.governance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

@Service
public class GovernanceService {

    private final JdbcTemplate jdbc;
    private final QualityTemplateExecutor executor;

    public GovernanceService(JdbcTemplate jdbc, QualityTemplateExecutor executor) {
        this.jdbc = jdbc;
        this.executor = executor;
    }

    public List<Map<String, Object>> domains() {
        return jdbc.queryForList(domainSelect() + " ORDER BY id");
    }

    public Map<String, Object> createDomain(DomainInput input) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO governance_domain(code,name,description,owner,"
                    + "criticality) VALUES(?,?,?,?,?)", new String[] { "id" });
            ps.setString(1, input.code());
            ps.setString(2, input.name());
            ps.setString(3, input.description());
            ps.setString(4, input.owner());
            ps.setString(5, input.criticality());
            return ps;
        }, keys);
        return jdbc.queryForMap(domainSelect() + " WHERE id=?", keys.getKey().longValue());
    }

    public Map<String, Object> updateDomain(long id, DomainInput input) {
        requireExists("governance_domain", id);
        jdbc.update("UPDATE governance_domain SET code=?,name=?,description=?,owner=?,criticality=? WHERE id=?",
                input.code(), input.name(), input.description(), input.owner(), input.criticality(), id);
        return jdbc.queryForMap(domainSelect() + " WHERE id=?", id);
    }

    public void deleteDomain(long id) {
        Integer refs = jdbc.queryForObject("SELECT COUNT(*) FROM governance_glossary WHERE domain_id=?", Integer.class, id);
        if (refs != null && refs > 0) {
            throw ApiException.badRequest("该域仍有关联业务术语，请先迁移或删除术语");
        }
        if (jdbc.update("DELETE FROM governance_domain WHERE id=?", id) == 0) {
            throw ApiException.notFound("数据域不存在");
        }
    }

    public List<Map<String, Object>> glossary(String query, Long domainId) {
        StringBuilder sql = new StringBuilder(glossarySelect() + " WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (domainId != null) {
            sql.append(" AND g.domain_id=?");
            args.add(domainId);
        }
        if (query != null && !query.isBlank()) {
            String like = "%" + query.trim().toLowerCase() + "%";
            sql.append(" AND (LOWER(g.term_code) LIKE ? OR LOWER(g.term_name) LIKE ? OR LOWER(g.definition) LIKE ? "
                    + "OR LOWER(g.synonyms) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY g.id DESC LIMIT 300");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    public Map<String, Object> createGlossary(GlossaryInput input) {
        requireExists("governance_domain", input.domainId());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO governance_glossary(domain_id,term_code,"
                    + "term_name,definition,synonyms,physical_mapping,owner,certified) VALUES(?,?,?,?,?,?,?,?)",
                    new String[] { "id" });
            setGlossary(ps, input);
            return ps;
        }, keys);
        return jdbc.queryForMap(glossarySelect() + " WHERE g.id=?", keys.getKey().longValue());
    }

    public Map<String, Object> updateGlossary(long id, GlossaryInput input) {
        requireExists("governance_glossary", id);
        requireExists("governance_domain", input.domainId());
        jdbc.update("UPDATE governance_glossary SET domain_id=?,term_code=?,term_name=?,definition=?,synonyms=?,"
                + "physical_mapping=?,owner=?,certified=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", input.domainId(),
                input.termCode(), input.termName(), input.definition(), input.synonyms(), input.physicalMapping(),
                input.owner(), input.certified(), id);
        return jdbc.queryForMap(glossarySelect() + " WHERE g.id=?", id);
    }

    public void deleteGlossary(long id) {
        if (jdbc.update("DELETE FROM governance_glossary WHERE id=?", id) == 0) {
            throw ApiException.notFound("业务术语不存在");
        }
    }

    public List<Map<String, Object>> rules(Long datasourceId, String table) {
        StringBuilder sql = new StringBuilder(ruleSelect() + " WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (datasourceId != null) {
            sql.append(" AND datasource_id=?");
            args.add(datasourceId);
        }
        if (table != null && !table.isBlank()) {
            sql.append(" AND LOWER(table_name)=LOWER(?)");
            args.add(table.trim());
        }
        sql.append(" ORDER BY id DESC LIMIT 300");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    public Map<String, Object> createRule(RuleInput input) {
        executor.validate(input.datasourceId(), input.databaseName(), input.tableName(), input.ruleType(),
                input.expression(), input.thresholdValue());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO governance_quality_rule(datasource_id,"
                    + "database_name,table_name,rule_name,rule_type,expression,threshold_value,severity,owner,enabled) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?)", new String[] { "id" });
            setRule(ps, input);
            return ps;
        }, keys);
        return jdbc.queryForMap(ruleSelect() + " WHERE id=?", keys.getKey().longValue());
    }

    public Map<String, Object> updateRule(long id, RuleInput input) {
        requireExists("governance_quality_rule", id);
        executor.validate(input.datasourceId(), input.databaseName(), input.tableName(), input.ruleType(),
                input.expression(), input.thresholdValue());
        jdbc.update("UPDATE governance_quality_rule SET datasource_id=?,database_name=?,table_name=?,rule_name=?,"
                + "rule_type=?,expression=?,threshold_value=?,severity=?,owner=?,enabled=? WHERE id=?",
                input.datasourceId(), input.databaseName(), input.tableName(), input.ruleName(), input.ruleType(),
                input.expression(), input.thresholdValue(), input.severity(), input.owner(), input.enabled(), id);
        return jdbc.queryForMap(ruleSelect() + " WHERE id=?", id);
    }

    public void deleteRule(long id) {
        jdbc.update("DELETE FROM governance_quality_result WHERE rule_id=?", id);
        if (jdbc.update("DELETE FROM governance_quality_rule WHERE id=?", id) == 0) {
            throw ApiException.notFound("质量规则不存在");
        }
    }

    public Map<String, Object> evaluate(Long ruleId) {
        List<Map<String, Object>> rules = ruleId == null
                ? jdbc.queryForList(ruleSelect() + " WHERE enabled=TRUE")
                : jdbc.queryForList(ruleSelect() + " WHERE id=? AND enabled=TRUE", ruleId);
        if (ruleId != null && rules.isEmpty()) {
            throw ApiException.notFound("规则不存在或已禁用");
        }
        int passed = 0;
        int failed = 0;
        int errors = 0;
        for (Map<String, Object> rule : rules) {
            long started = System.nanoTime();
            String status;
            BigDecimal actual = null;
            String message;
            try {
                QualityTemplateExecutor.Measurement measurement = executor.execute(rule);
                actual = measurement.actualValue();
                if (actual == null) {
                    status = "ERROR";
                    message = measurement.detail() == null ? "没有可评估的数据水位线" : measurement.detail();
                }
                else {
                    QualityRuleType type = QualityRuleType.from((String) rule.get("ruleType"));
                    boolean pass = executor.passes(type, actual, (BigDecimal) rule.get("thresholdValue"));
                    status = pass ? "PASS" : "FAIL";
                    message = measurement.detail();
                }
            }
            catch (RuntimeException exception) {
                status = "ERROR";
                message = exception.getMessage() == null ? "质量执行失败" : exception.getMessage();
                if (message.length() > 900) {
                    message = message.substring(0, 900);
                }
            }
            long duration = (System.nanoTime() - started) / 1_000_000;
            jdbc.update("INSERT INTO governance_quality_result(rule_id,status,actual_value,message,duration_ms) "
                    + "VALUES(?,?,?,?,?)", rule.get("id"), status, actual, message, duration);
            jdbc.update("UPDATE governance_quality_rule SET last_status=?,last_value=?,last_run_at=CURRENT_TIMESTAMP "
                    + "WHERE id=?", status, actual, rule.get("id"));
            if (status.equals("PASS")) {
                passed++;
            }
            else if (status.equals("FAIL")) {
                failed++;
            }
            else {
                errors++;
            }
        }
        return Map.of("evaluated", rules.size(), "passed", passed, "failed", failed, "errors", errors);
    }

    public List<Map<String, Object>> results(Long ruleId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        if (ruleId != null) {
            return jdbc.queryForList(resultSelect() + " WHERE r.rule_id=? ORDER BY r.id DESC LIMIT " + safeLimit, ruleId);
        }
        return jdbc.queryForList(resultSelect() + " ORDER BY r.id DESC LIMIT " + safeLimit);
    }

    public PageResponse<Map<String, Object>> results(Long ruleId, PageRequest request) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (ruleId != null) {
            where.append(" AND r.rule_id=?");
            args.add(ruleId);
        }
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_result r "
                + "JOIN governance_quality_rule q ON q.id=r.rule_id" + where, Long.class, args.toArray());
        long total = counted == null ? 0 : counted;
        List<Map<String, Object>> items = List.of();
        if (request.offset() < total) {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(request.size());
            pageArgs.add(request.offset());
            items = jdbc.queryForList(resultSelect() + where + " ORDER BY r.id DESC LIMIT ? OFFSET ?",
                    pageArgs.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("domains", count("governance_domain"));
        result.put("terms", count("governance_glossary"));
        result.put("certifiedTerms", jdbc.queryForObject("SELECT COUNT(*) FROM governance_glossary WHERE certified=TRUE",
                Long.class));
        result.put("rules", count("governance_quality_rule"));
        result.put("enabledRules", jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_rule WHERE enabled=TRUE",
                Long.class));
        result.put("passingRules", jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_rule WHERE last_status='PASS'",
                Long.class));
        result.put("failingRules", jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_rule WHERE last_status='FAIL'",
                Long.class));
        result.put("errorRules", jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_rule WHERE last_status='ERROR'",
                Long.class));
        result.put("notRunRules", jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_rule WHERE last_run_at IS NULL",
                Long.class));
        Long denominator = jdbc.queryForObject("SELECT COUNT(*) FROM governance_quality_rule WHERE last_status IN ('PASS','FAIL')",
                Long.class);
        BigDecimal passRate = denominator == null || denominator == 0 ? BigDecimal.ZERO
                : BigDecimal.valueOf(((Number) result.get("passingRules")).longValue()).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
        result.put("passRate", passRate);
        result.put("passRateDenominator", denominator);
        result.put("hiveAssets", count("hive_table_asset"));
        return result;
    }

    private long count(String table) {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return value == null ? 0 : value;
    }

    private void requireExists(String table, long id) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id=?", Integer.class, id);
        if (count == null || count == 0) {
            throw ApiException.notFound("治理对象不存在: " + table + "/" + id);
        }
    }

    private void setGlossary(PreparedStatement ps, GlossaryInput input) throws java.sql.SQLException {
        ps.setLong(1, input.domainId());
        ps.setString(2, input.termCode());
        ps.setString(3, input.termName());
        ps.setString(4, input.definition());
        ps.setString(5, input.synonyms());
        ps.setString(6, input.physicalMapping());
        ps.setString(7, input.owner());
        ps.setBoolean(8, input.certified());
    }

    private void setRule(PreparedStatement ps, RuleInput input) throws java.sql.SQLException {
        if (input.datasourceId() == null) {
            ps.setNull(1, java.sql.Types.BIGINT);
        }
        else {
            ps.setLong(1, input.datasourceId());
        }
        ps.setString(2, input.databaseName());
        ps.setString(3, input.tableName());
        ps.setString(4, input.ruleName());
        ps.setString(5, input.ruleType());
        ps.setString(6, input.expression());
        ps.setBigDecimal(7, input.thresholdValue());
        ps.setString(8, input.severity());
        ps.setString(9, input.owner());
        ps.setBoolean(10, input.enabled());
    }

    private String domainSelect() {
        return "SELECT id,code,name,description,owner,criticality,created_at AS \"createdAt\" FROM governance_domain";
    }

    private String glossarySelect() {
        return "SELECT g.id,g.domain_id AS \"domainId\",d.name AS \"domainName\",g.term_code AS \"termCode\","
                + "g.term_name AS \"termName\",g.definition,g.synonyms,g.physical_mapping AS \"physicalMapping\","
                + "g.owner,g.certified,g.created_at AS \"createdAt\",g.updated_at AS \"updatedAt\" "
                + "FROM governance_glossary g JOIN governance_domain d ON d.id=g.domain_id";
    }

    private String ruleSelect() {
        return "SELECT id,datasource_id AS \"datasourceId\",database_name AS \"databaseName\",table_name AS \"tableName\","
                + "rule_name AS \"ruleName\",rule_type AS \"ruleType\",expression,threshold_value AS \"thresholdValue\","
                + "severity,owner,enabled,last_status AS \"lastStatus\",last_value AS \"lastValue\","
                + "last_run_at AS \"lastRunAt\",created_at AS \"createdAt\" FROM governance_quality_rule";
    }

    private String resultSelect() {
        return "SELECT r.id,r.rule_id AS \"ruleId\",q.rule_name AS \"ruleName\",r.status,r.actual_value AS \"actualValue\","
                + "q.threshold_value AS \"thresholdValue\",r.message,r.duration_ms AS \"durationMs\","
                + "r.created_at AS \"createdAt\" FROM governance_quality_result r "
                + "JOIN governance_quality_rule q ON q.id=r.rule_id";
    }

    public record DomainInput(String code, String name, String description, String owner, String criticality) {
        public DomainInput {
            criticality = criticality == null || criticality.isBlank() ? "NORMAL" : criticality;
        }
    }

    public record GlossaryInput(Long domainId, String termCode, String termName, String definition, String synonyms,
            String physicalMapping, String owner, Boolean certified) {
        public GlossaryInput {
            certified = certified != null && certified;
        }
    }

    public record RuleInput(Long datasourceId, String databaseName, String tableName, String ruleName, String ruleType,
            String expression, BigDecimal thresholdValue, String severity, String owner, Boolean enabled) {
        public RuleInput {
            enabled = enabled == null || enabled;
            severity = severity == null || severity.isBlank() ? "WARN" : severity;
        }
    }
}
