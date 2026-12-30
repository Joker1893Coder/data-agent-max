/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.workspace;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final JdbcTemplate jdbc;
    private final ChatService chat;

    public ReportController(JdbcTemplate jdbc, ChatService chat) {
        this.jdbc = jdbc;
        this.chat = chat;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        CurrentUser user = AuthContext.current();
        String where = user.isAdmin() ? "" : " WHERE r.user_id=" + user.id();
        return ApiResponse.ok(jdbc.queryForList("SELECT r.id,r.user_id AS \"userId\",u.display_name AS \"ownerName\","
                + "r.title,r.format,r.status,r.schedule_cron AS \"scheduleCron\",r.created_at AS \"createdAt\" "
                + "FROM report_config r JOIN app_user u ON u.id=r.user_id" + where + " ORDER BY r.id DESC LIMIT 200"));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody ReportRequest request) {
        CurrentUser user = AuthContext.current();
        AuthContext.requireAnalyst();
        ChatService.ChatAnswer answer = chat.ask(request.question(), null, null, false);
        String content = request.format().equals("HTML") ? html(request.title(), answer) : markdown(request.title(), answer);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO report_config(user_id,title,format,content,status) "
                    + "VALUES(?,?,?,?,'READY')", new String[] { "id" });
            ps.setLong(1, user.id());
            ps.setString(2, request.title());
            ps.setString(3, request.format());
            ps.setString(4, content);
            return ps;
        }, keys);
        return ApiResponse.ok(jdbc.queryForMap("SELECT id,user_id AS \"userId\",title,format,status,"
                + "created_at AS \"createdAt\" FROM report_config WHERE id=?", keys.getKey().longValue()));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable long id) {
        CurrentUser user = AuthContext.current();
        List<Map<String, Object>> reports = jdbc.queryForList("SELECT * FROM report_config WHERE id=?", id);
        if (reports.isEmpty()) {
            throw ApiException.notFound("报告不存在");
        }
        Map<String, Object> report = reports.get(0);
        long owner = ((Number) report.get("user_id")).longValue();
        if (!user.isAdmin() && owner != user.id()) {
            throw ApiException.forbidden("无权下载其他用户的报告");
        }
        String format = report.get("format").toString();
        String extension = format.equals("HTML") ? ".html" : ".md";
        MediaType type = format.equals("HTML") ? MediaType.TEXT_HTML
                : new MediaType("text", "markdown", StandardCharsets.UTF_8);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename("report-" + id + extension, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString()).contentType(type)
                .body(report.get("content").toString().getBytes(StandardCharsets.UTF_8));
    }

    private String markdown(String title, ChatService.ChatAnswer answer) {
        StringBuilder md = new StringBuilder("# ").append(title).append("\n\n> 由 Data Agent Max 基于实际查询生成；Trace: ")
                .append(answer.traceId()).append("\n\n").append(answer.answer()).append("\n\n## 查询 SQL\n\n```sql\n")
                .append(answer.sql()).append("\n```\n\n## 数据明细\n\n");
        md.append("| ").append(String.join(" | ", answer.columns())).append(" |\n");
        md.append("| ").append(String.join(" | ", answer.columns().stream().map(c -> "---").toList())).append(" |\n");
        answer.rows().stream().limit(100).forEach(row -> md.append("| ")
                .append(String.join(" | ", row.stream().map(v -> String.valueOf(v).replace("|", "\\|")).toList()))
                .append(" |\n"));
        return md.append("\n生成时间：").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .append("\n").toString();
    }

    private String html(String title, ChatService.ChatAnswer answer) {
        StringBuilder html = new StringBuilder("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>")
                .append("<meta name='viewport' content='width=device-width'><title>").append(escape(title))
                .append("</title><style>body{font-family:system-ui,'Microsoft YaHei';max-width:1100px;margin:40px auto;")
                .append("padding:0 24px;color:#172033;background:#f7f9fc}main{background:white;padding:32px;border-radius:20px;")
                .append("box-shadow:0 12px 40px #17203312}table{border-collapse:collapse;width:100%;font-size:14px}th,td")
                .append("{padding:10px;border-bottom:1px solid #e8edf4;text-align:left}th{background:#f0f5ff}pre")
                .append("{white-space:pre-wrap;background:#101a30;color:#d7e4ff;padding:18px;border-radius:12px}.trace{color:#667085}</style>")
                .append("</head><body><main><h1>").append(escape(title)).append("</h1><p class='trace'>Data Agent Max · Trace ")
                .append(answer.traceId()).append("</p><section>").append(escape(answer.answer()).replace("\n", "<br>"))
                .append("</section><h2>查询 SQL</h2><pre>").append(escape(answer.sql())).append("</pre><h2>数据明细</h2>")
                .append("<div style='overflow:auto'><table><thead><tr>");
        answer.columns().forEach(column -> html.append("<th>").append(escape(column)).append("</th>"));
        html.append("</tr></thead><tbody>");
        answer.rows().stream().limit(100).forEach(row -> {
            html.append("<tr>");
            row.forEach(value -> html.append("<td>").append(escape(String.valueOf(value))).append("</td>"));
            html.append("</tr>");
        });
        return html.append("</tbody></table></div><p>最多展示前 100 行；完整结果请通过授权 CSV 导出。</p></main></body></html>")
                .toString();
    }

    private String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    public record ReportRequest(@NotBlank @Size(max = 200) String title,
            @NotBlank @Pattern(regexp = "HTML|MARKDOWN") String format,
            @NotBlank @Size(max = 2000) String question) {
    }
}
