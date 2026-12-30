/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/** Persists and downloads immutable, task-grounded deliverables. */
@Service
public class DeliverableService {

    private static final String VIEW_COLUMNS = "id,task_id,user_id,title,format,mime_type,status,created_at";

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    private final AnalysisNarrativeService narratives;

    private final PptxService pptx;

    public DeliverableService(JdbcTemplate jdbc, ObjectMapper objectMapper, AnalysisNarrativeService narratives,
            PptxService pptx) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.narratives = narratives;
        this.pptx = pptx;
    }

    public PageResponse<DeliverableView> list(int page, int size) {
        return list(PageRequest.of(page, size), AuthContext.current());
    }

    public PageResponse<DeliverableView> list(PageRequest request, CurrentUser user) {
        String where = user.isAdmin() ? "" : " WHERE user_id=?";
        Object[] filters = user.isAdmin() ? new Object[0] : new Object[] { user.id() };
        Long counted = jdbc.queryForObject("SELECT COUNT(*) FROM deliverable" + where, Long.class, filters);
        long total = counted == null ? 0 : counted;
        List<DeliverableView> items = List.of();
        if (request.offset() < total) {
            List<Object> arguments = new ArrayList<>(List.of(filters));
            arguments.add(request.size());
            arguments.add(request.offset());
            items = jdbc.query("SELECT " + VIEW_COLUMNS + " FROM deliverable" + where
                    + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?", this::mapView, arguments.toArray());
        }
        return PageResponse.of(items, request, total);
    }

    public DeliverableView create(String taskId, String title, String format) {
        return create(taskId, title, format, AuthContext.current());
    }

    public DeliverableView create(String taskId, String title, String format, CurrentUser user) {
        if (taskId == null || taskId.isBlank()) {
            throw ApiException.badRequest("taskId 不能为空");
        }
        if (title == null || title.isBlank() || title.length() > 200) {
            throw ApiException.badRequest("交付物标题不能为空且不能超过 200 个字符");
        }
        DeliverableFormat deliverableFormat = DeliverableFormat.parse(format);
        AnalysisNarrative narrative = narratives.analyze(taskId.trim(), title.trim(), user);
        byte[] bytes = switch (deliverableFormat) {
            case HTML -> renderHtml(narrative).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            case MARKDOWN -> renderMarkdown(narrative).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            case JSON -> renderJson(narrative).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            case PPTX -> pptx.generate(narrative);
        };
        String evidenceJson = writeJson(narrative.evidence());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("INSERT INTO deliverable(task_id,user_id,title,"
                    + "format,content,content_blob,mime_type,status,evidence_json) VALUES(?,?,?,?,?,?,?,?,?)",
                    new String[] { "id" });
            statement.setString(1, narrative.taskId());
            statement.setLong(2, user.id());
            statement.setString(3, narrative.title());
            statement.setString(4, deliverableFormat.name());
            if (deliverableFormat == DeliverableFormat.PPTX) {
                statement.setNull(5, java.sql.Types.CLOB);
                statement.setBytes(6, bytes);
            }
            else {
                statement.setString(5, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                statement.setNull(6, java.sql.Types.BLOB);
            }
            statement.setString(7, deliverableFormat.mimeType());
            statement.setString(8, "READY");
            statement.setString(9, evidenceJson);
            return statement;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("交付物已写入但未返回 ID");
        }
        return findView(key.longValue(), user);
    }

    public DownloadContent download(long id) {
        return download(id, AuthContext.current());
    }

    public DownloadContent download(long id, CurrentUser user) {
        List<StoredDeliverable> stored = jdbc.query("SELECT id,user_id,title,format,content,content_blob,mime_type "
                + "FROM deliverable WHERE id=?", (rs, rowNum) -> new StoredDeliverable(rs.getLong("id"),
                        rs.getLong("user_id"), rs.getString("title"), rs.getString("format"), rs.getString("content"),
                        rs.getBytes("content_blob"), rs.getString("mime_type")), id);
        if (stored.isEmpty()) {
            throw ApiException.notFound("交付物不存在");
        }
        StoredDeliverable deliverable = stored.get(0);
        if (!user.isAdmin() && !user.id().equals(deliverable.userId())) {
            throw ApiException.forbidden("无权下载其他用户的交付物");
        }
        byte[] content = deliverable.blob() != null ? deliverable.blob()
                : deliverable.content() == null ? new byte[0]
                        : deliverable.content().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (content.length == 0) {
            throw ApiException.notFound("交付物内容不存在");
        }
        DeliverableFormat format = DeliverableFormat.parse(deliverable.format());
        return new DownloadContent(content, MediaType.parseMediaType(deliverable.mimeType()),
                safeFilename(deliverable.title(), deliverable.id(), format));
    }

    public String renderJson(AnalysisNarrative narrative) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(narrative);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法序列化交付分析", ex);
        }
    }

    public String renderMarkdown(AnalysisNarrative narrative) {
        StringBuilder out = new StringBuilder(16_384);
        out.append("# ").append(md(narrative.title())).append("\n\n");
        out.append("- 任务 ID：`").append(md(narrative.taskId())).append("`\n");
        out.append("- 领域：").append(md(narrative.domainCode())).append("\n");
        out.append("- 问题：").append(md(narrative.question())).append("\n");
        out.append("- 生成时间：").append(md(narrative.generatedAt())).append("\n\n");
        out.append("## 执行摘要\n\n").append(md(narrative.summary())).append("\n\n");
        out.append("## 已验证发现\n\n");
        for (AnalysisNarrative.Finding finding : narrative.findings()) {
            out.append("- **步骤 ").append(finding.stepId()).append(" · ").append(md(finding.stepType())).append(" · ")
                    .append(md(finding.title())).append("**：").append(md(finding.statement())).append("（Trace：")
                    .append(md(nullText(finding.traceId()))).append("）\n");
        }
        out.append("\n## 贡献维度\n\n");
        out.append("> 贡献度来自已展示实际查询行，不代表因果关系。\n\n");
        out.append("| 维度 | 指标 | 实际值 | 贡献度 | 步骤 | Trace |\n");
        out.append("| --- | --- | ---: | ---: | ---: | --- |\n");
        if (narrative.dimensionContributions().isEmpty()) {
            out.append("| 无可计算维度 | 未补造数据 | — | — | — | — |\n");
        }
        for (AnalysisNarrative.DimensionContribution item : narrative.dimensionContributions()) {
            out.append("| ").append(mdCell(item.dimension())).append(" | ").append(mdCell(item.metric())).append(" | ")
                    .append(item.value()).append(" | ")
                    .append(item.sharePercent() == null ? "不适用" : String.format(Locale.ROOT, "%.2f%%",
                            item.sharePercent()))
                    .append(" | ").append(item.stepId()).append(" | ").append(mdCell(nullText(item.traceId())))
                    .append(" |\n");
        }
        out.append("\n## 实际查询结果\n\n");
        for (AnalysisNarrative.QueryTable table : narrative.tables()) {
            out.append("### 步骤 ").append(table.stepId()).append(" · ").append(md(table.title())).append("\n\n");
            out.append("Trace：").append(md(nullText(table.traceId()))).append("；源结果行数：")
                    .append(table.sourceRowCount()).append("；有界摘录：").append(table.truncated() ? "是" : "否")
                    .append("\n\n");
            markdownTable(out, table);
        }
        out.append("\n## 建议\n\n");
        narrative.suggestions().forEach(item -> out.append("- ").append(md(item)).append('\n'));
        out.append("\n## 假设与局限\n\n");
        narrative.limitations().forEach(item -> out.append("- ").append(md(item)).append('\n'));
        out.append("\n## 步骤 / SQL / Trace 证据\n\n");
        for (AnalysisNarrative.Evidence evidence : narrative.evidence()) {
            out.append("### 步骤 ").append(evidence.stepId()).append(" · ").append(md(evidence.title())).append("\n\n");
            out.append("状态：").append(md(evidence.status())).append("；Trace：").append(md(nullText(evidence.traceId())))
                    .append("\n\n");
            evidence.links().forEach(link -> out.append("- [证据链接](").append(link).append(")\n"));
            if (evidence.sql() != null && !evidence.sql().isBlank()) {
                out.append("\nSQL：\n\n");
                codeFence(out, evidence.sql());
            }
            for (AnalysisNarrative.DocumentCitation citation : evidence.documentCitations()) {
                out.append("- 文档证据：").append(md(nullText(citation.source()))).append("；chunk：")
                        .append(md(nullText(citation.chunkId()))).append("；").append(md(nullText(citation.excerpt())))
                        .append('\n');
            }
            out.append('\n');
        }
        return out.toString();
    }

    public String renderHtml(AnalysisNarrative narrative) {
        StringBuilder out = new StringBuilder(24_000);
        out.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>")
                .append(html(narrative.title())).append("</title><style>")
                .append("body{font-family:system-ui,sans-serif;max-width:1180px;margin:2rem auto;padding:0 1rem;")
                .append("color:#182d4b;line-height:1.55}table{border-collapse:collapse;width:100%;margin:1rem 0}")
                .append("th,td{border:1px solid #ccd7e4;padding:.45rem;text-align:left;vertical-align:top}")
                .append("th{background:#eaf1f8}pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#f4f6f8;")
                .append("padding:1rem}.muted{color:#56677a}section{margin:2rem 0}</style></head><body>");
        out.append("<h1>").append(html(narrative.title())).append("</h1><p class=\"muted\">任务 ")
                .append(html(narrative.taskId())).append(" · 领域 ").append(html(narrative.domainCode()))
                .append(" · ").append(html(narrative.generatedAt())).append("</p><p><strong>问题：</strong>")
                .append(html(narrative.question())).append("</p>");
        out.append("<section><h2>执行摘要</h2><p>").append(html(narrative.summary()).replace("\n", "<br>"))
                .append("</p></section>");
        out.append("<section><h2>已验证发现</h2><ol>");
        for (AnalysisNarrative.Finding finding : narrative.findings()) {
            out.append("<li><strong>步骤 ").append(finding.stepId()).append(" · ").append(html(finding.stepType()))
                    .append(" · ").append(html(finding.title())).append("</strong><br>")
                    .append(html(finding.statement())).append("<br><small>Trace：")
                    .append(html(nullText(finding.traceId()))).append("</small></li>");
        }
        out.append("</ol></section><section><h2>贡献维度</h2><p>贡献度来自已展示实际查询行，不代表因果关系。</p>")
                .append("<table><thead><tr><th>维度</th><th>指标</th><th>实际值</th><th>贡献度</th><th>步骤</th>")
                .append("<th>Trace</th></tr></thead><tbody>");
        if (narrative.dimensionContributions().isEmpty()) {
            out.append("<tr><td>无可计算维度</td><td>未补造数据</td><td>—</td><td>—</td><td>—</td><td>—</td></tr>");
        }
        for (AnalysisNarrative.DimensionContribution item : narrative.dimensionContributions()) {
            out.append("<tr><td>").append(html(item.dimension())).append("</td><td>").append(html(item.metric()))
                    .append("</td><td>").append(item.value()).append("</td><td>")
                    .append(item.sharePercent() == null ? "不适用"
                            : String.format(Locale.ROOT, "%.2f%%", item.sharePercent()))
                    .append("</td><td>").append(item.stepId()).append("</td><td>")
                    .append(html(nullText(item.traceId()))).append("</td></tr>");
        }
        out.append("</tbody></table></section><section><h2>实际查询结果</h2>");
        for (AnalysisNarrative.QueryTable table : narrative.tables()) {
            out.append("<h3>步骤 ").append(table.stepId()).append(" · ").append(html(table.title()))
                    .append("</h3><p>Trace：").append(html(nullText(table.traceId()))).append("；源结果行数：")
                    .append(table.sourceRowCount()).append("；有界摘录：").append(table.truncated() ? "是" : "否")
                    .append("</p>");
            htmlTable(out, table);
        }
        out.append("</section><section><h2>建议</h2><ul>");
        narrative.suggestions().forEach(item -> out.append("<li>").append(html(item)).append("</li>"));
        out.append("</ul></section><section><h2>假设与局限</h2><ul>");
        narrative.limitations().forEach(item -> out.append("<li>").append(html(item)).append("</li>"));
        out.append("</ul></section><section><h2>步骤 / SQL / Trace 证据</h2>");
        for (AnalysisNarrative.Evidence evidence : narrative.evidence()) {
            out.append("<article><h3>步骤 ").append(evidence.stepId()).append(" · ").append(html(evidence.title()))
                    .append("</h3><p>状态：").append(html(evidence.status())).append("；Trace：")
                    .append(html(nullText(evidence.traceId()))).append("</p><ul>");
            evidence.links().forEach(link -> out.append("<li><a href=\"").append(html(link))
                    .append("\">证据链接</a></li>"));
            out.append("</ul>");
            if (evidence.sql() != null && !evidence.sql().isBlank()) {
                out.append("<pre><code>").append(html(evidence.sql())).append("</code></pre>");
            }
            for (AnalysisNarrative.DocumentCitation citation : evidence.documentCitations()) {
                out.append("<p>文档证据：").append(html(nullText(citation.source()))).append("；chunk：")
                        .append(html(nullText(citation.chunkId()))).append("；")
                        .append(html(nullText(citation.excerpt()))).append("</p>");
            }
            out.append("</article>");
        }
        return out.append("</section></body></html>").toString();
    }

    private void markdownTable(StringBuilder out, AnalysisNarrative.QueryTable table) {
        out.append('|');
        table.columns().forEach(column -> out.append(' ').append(mdCell(column)).append(" |"));
        out.append("\n|");
        table.columns().forEach(column -> out.append(" --- |"));
        out.append('\n');
        for (List<Object> row : table.rows()) {
            out.append('|');
            row.forEach(value -> out.append(' ').append(mdCell(String.valueOf(value))).append(" |"));
            out.append('\n');
        }
    }

    private void htmlTable(StringBuilder out, AnalysisNarrative.QueryTable table) {
        out.append("<table><thead><tr>");
        table.columns().forEach(column -> out.append("<th>").append(html(column)).append("</th>"));
        out.append("</tr></thead><tbody>");
        for (List<Object> row : table.rows()) {
            out.append("<tr>");
            row.forEach(value -> out.append("<td>").append(html(String.valueOf(value))).append("</td>"));
            out.append("</tr>");
        }
        out.append("</tbody></table>");
    }

    private void codeFence(StringBuilder out, String sql) {
        int longest = 0;
        int current = 0;
        for (int index = 0; index < sql.length(); index++) {
            current = sql.charAt(index) == '`' ? current + 1 : 0;
            longest = Math.max(longest, current);
        }
        String fence = "`".repeat(Math.max(3, longest + 1));
        out.append(fence).append("sql\n").append(sql).append('\n').append(fence).append("\n\n");
    }

    private String md(String value) {
        return html(nullToEmpty(value)).replace("\\", "\\\\").replace("\r\n", "<br>").replace("\n", "<br>");
    }

    private String mdCell(String value) {
        return md(value).replace("|", "\\|");
    }

    private String html(String value) {
        return nullToEmpty(value).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private String nullText(String value) {
        return value == null || value.isBlank() ? "未记录" : value;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法持久化交付证据", ex);
        }
    }

    private DeliverableView findView(long id, CurrentUser user) {
        List<DeliverableView> result = jdbc.query("SELECT " + VIEW_COLUMNS + " FROM deliverable WHERE id=?",
                this::mapView, id);
        if (result.isEmpty()) {
            throw ApiException.notFound("交付物不存在");
        }
        DeliverableView view = result.get(0);
        if (!user.isAdmin() && !user.id().equals(view.userId())) {
            throw ApiException.forbidden("无权查看其他用户的交付物");
        }
        return view;
    }

    private DeliverableView mapView(ResultSet rs, int rowNum) throws SQLException {
        long id = rs.getLong("id");
        return new DeliverableView(id, rs.getString("task_id"), rs.getLong("user_id"), rs.getString("title"),
                rs.getString("format"), rs.getString("mime_type"), rs.getString("status"),
                "/api/deliverables/" + id + "/download", timestamp(rs.getTimestamp("created_at")));
    }

    private String timestamp(Timestamp value) {
        return value == null ? null : value.toLocalDateTime().toString();
    }

    private String safeFilename(String title, long id, DeliverableFormat format) {
        String cleaned = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (cleaned.length() > 100) {
            cleaned = cleaned.substring(0, 100).trim();
        }
        if (cleaned.isEmpty()) {
            cleaned = "deliverable";
        }
        return cleaned + "-" + id + format.extension();
    }

    public record DeliverableView(long id, String taskId, long userId, String title, String format, String mimeType,
            String status, String downloadUrl, String createdAt) {
    }

    public record DownloadContent(byte[] content, MediaType mediaType, String filename) {
    }

    private record StoredDeliverable(long id, long userId, String title, String format, String content, byte[] blob,
            String mimeType) {
    }

    public enum DeliverableFormat {
        HTML("text/html;charset=UTF-8", ".html"),
        MARKDOWN("text/markdown;charset=UTF-8", ".md"),
        PPTX("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx"),
        JSON("application/json;charset=UTF-8", ".json");

        private final String mimeType;

        private final String extension;

        DeliverableFormat(String mimeType, String extension) {
            this.mimeType = mimeType;
            this.extension = extension;
        }

        public String mimeType() {
            return mimeType;
        }

        public String extension() {
            return extension;
        }

        public static DeliverableFormat parse(String value) {
            if (value == null || value.isBlank()) {
                throw ApiException.badRequest("format 必须为 HTML、MARKDOWN、PPTX 或 JSON");
            }
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            }
            catch (IllegalArgumentException ex) {
                throw ApiException.badRequest("format 必须为 HTML、MARKDOWN、PPTX 或 JSON");
            }
        }
    }
}
