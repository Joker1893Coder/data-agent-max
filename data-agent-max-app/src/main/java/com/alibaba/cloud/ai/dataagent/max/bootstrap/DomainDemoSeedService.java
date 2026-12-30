/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.domain.LocalTextIndex;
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

/** Idempotent v4 examples. Existing domains, documents and definitions are never overwritten. */
@Component
@ConditionalOnProperty(name = "max.data.seed-enabled", havingValue = "true", matchIfMissing = true)
@Order(Ordered.LOWEST_PRECEDENCE)
public class DomainDemoSeedService implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    public DomainDemoSeedService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Long admin = userId("admin");
        Long analyst = userId("analyst");
        Long viewer = userId("viewer");
        if (admin == null) {
            return;
        }
        seedDomain("GLOBAL", "全局公共知识域", "跨域共享的认证业务术语（DEMO）。", admin, false);
        seedDomain("SALES", "销售演示域", "SALES DEMO 订单与经营复盘知识。", admin, true);
        seedDomain("FINANCE", "财务演示域", "财务核算与管理口径知识（DEMO）。", admin, true);
        seedDomain("HR", "人力资源私有域", "HR 私有规则，仅域所有者和授权成员可检索（DEMO）。", admin, false);

        member("GLOBAL", admin, "MANAGE");
        member("SALES", admin, "MANAGE");
        member("FINANCE", admin, "MANAGE");
        member("HR", admin, "MANAGE");
        if (analyst != null) {
            member("SALES", analyst, "WRITE");
        }
        if (viewer != null) {
            member("FINANCE", viewer, "READ");
        }

        document("GLOBAL", "GLOBAL DEMO 公共术语", """
                GLOBAL DEMO 公共术语。
                净销售额是订单扣除折扣后的金额，语义表达式为 SUM(net_amount)。
                订单量是业务订单的去重数量，语义表达式为 COUNT(DISTINCT id)。
                客单价是净销售额除以去重订单量；除数为零时不返回无限值。
                这些术语由全局公共知识域提供，只有 inheritGlobal=true 的域才继承。
                """, "PUBLIC,TERMS,DEMO");
        document("SALES", "SALES DEMO 业务复盘规则", """
                SALES DEMO 业务复盘规则。
                销售下降复盘应先比较当前期与基期的净销售额，再按区域和渠道拆分贡献。
                贡献变化表示各维度对总变化的算术贡献，不代表已证明的因果关系。
                净销售额使用 SUM(net_amount)，订单量使用 COUNT(DISTINCT id)，日期字段为 order_date。
                查询必须保留用户区域权限；结果为空或截断时应明确披露，不能编造经营结论。
                """, "SALES,BUSINESS,DEMO");
        document("FINANCE", "FINANCE DEMO 核算边界", """
                FINANCE DEMO 核算边界。
                财务域用于管理口径复核。销售分析结果不能直接替代法定财务凭证或审计结论。
                """, "FINANCE,DEMO");
        document("HR", "HR PRIVATE DEMO 离职补偿规则", """
                HR PRIVATE DEMO 离职补偿规则。
                离职补偿密封示例编号 HR-SEALED-7429，只能由 HR 域成员查阅。
                任何 SALES 或 FINANCE 域检索都不得返回本段内容；实际人事决定必须遵循当地法律和正式流程。
                """, "HR,PRIVATE,DEMO");

        semanticViews();
    }

    private void seedDomain(String code, String name, String description, long ownerId, boolean inheritGlobal) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM domain_workspace WHERE code=?", Long.class, code);
        if (count != null && count > 0) {
            return;
        }
        jdbc.update("INSERT INTO domain_workspace(code,name,description,owner_id,inherit_global) VALUES(?,?,?,?,?)",
                code, name, description, ownerId, inheritGlobal);
    }

    private void member(String domainCode, long userId, String accessLevel) {
        jdbc.update("INSERT INTO domain_member(domain_id,user_id,access_level) "
                + "SELECT id,?,? FROM domain_workspace WHERE code=? AND NOT EXISTS("
                + "SELECT 1 FROM domain_member m WHERE m.domain_id=domain_workspace.id AND m.user_id=?)",
                userId, accessLevel, domainCode, userId);
    }

    private void document(String domainCode, String title, String content, String tags) {
        Long domainId = jdbc.queryForObject("SELECT id FROM domain_workspace WHERE code=?", Long.class, domainCode);
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM domain_document WHERE domain_id=? AND title=?", Long.class,
                domainId, title);
        if (domainId == null || (count != null && count > 0)) {
            return;
        }
        Long admin = userId("admin");
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO domain_document(domain_id,title,doc_type,"
                    + "content,tags,source_name,checksum,status,created_by) VALUES(?,?,'MARKDOWN',?,?,?,?,'INDEXED',?)",
                    new String[] { "id" });
            ps.setLong(1, domainId);
            ps.setString(2, title);
            ps.setString(3, content);
            ps.setString(4, tags);
            ps.setString(5, title + ".md");
            ps.setString(6, LocalTextIndex.sha256(content));
            ps.setLong(7, admin);
            return ps;
        }, keys);
        long documentId = keys.getKey().longValue();
        List<LocalTextIndex.Chunk> chunks = LocalTextIndex.chunks(content);
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            LocalTextIndex.Chunk chunk = chunks.get(i);
            rows.add(new Object[] { documentId, domainId, i, chunk.content(), chunk.contentHash(), chunk.vectorJson(),
                    chunk.tokenCount() });
        }
        jdbc.batchUpdate("INSERT INTO rag_chunk(document_id,domain_id,chunk_index,content,content_hash,vector_json,"
                + "token_count) VALUES(?,?,?,?,?,?,?)", rows);
    }

    private void semanticViews() {
        view("SALES_REVENUE", "净销售额", "按订单净金额求和；扣除折扣，按 order_date 过滤。", "revenue",
                "SUM(net_amount)", "region,channel,status,payment_method,salesperson");
        view("SALES_ORDERS", "订单量", "按订单主键去重计数；一笔订单只计一次。", "orders", "COUNT(DISTINCT id)",
                "region,channel,status,payment_method,salesperson");
        view("SALES_AOV", "平均客单价", "净销售额除以去重订单量；零订单时由 NULLIF 返回空值。", "average_order_value",
                "SUM(net_amount) / NULLIF(COUNT(DISTINCT id), 0)", "region,channel,status,payment_method");
        view("SALES_DISCOUNT_RATE", "折扣率", "折扣金额合计除以原始订单金额合计。", "discount_rate",
                "SUM(discount_amount) / NULLIF(SUM(gross_amount), 0)", "region,channel,status,payment_method");
    }

    private void view(String code, String name, String description, String metricCode, String expression,
            String dimensions) {
        jdbc.update("INSERT INTO semantic_view(code,name,domain_code,description,metric_code,metric_expression,"
                + "date_column,dimension_whitelist,owner,enabled,version) "
                + "SELECT ?,?,?,?,?,?,'order_date',?,'admin',TRUE,1 WHERE NOT EXISTS("
                + "SELECT 1 FROM semantic_view WHERE code=?)", code, name, "SALES", description, metricCode, expression,
                dimensions, code);
    }

    private Long userId(String username) {
        return jdbc.query("SELECT id FROM app_user WHERE username=?", rs -> rs.next() ? rs.getLong(1) : null, username);
    }
}
