/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.alibaba.cloud.ai.dataagent.max.auth.AuthContext;
import com.alibaba.cloud.ai.dataagent.max.auth.AuthenticatedSession;
import com.alibaba.cloud.ai.dataagent.max.auth.CurrentUser;
import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeliverableServiceTest {

    private static final String TASK_ID = "11111111-1111-1111-1111-111111111111";

    private static final String TRACE_ID = "22222222-2222-2222-2222-222222222222";

    private JdbcTemplate jdbc;

    private ObjectMapper objectMapper;

    private DeliverableService service;

    private DeliverableController controller;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        objectMapper = new ObjectMapper();
        AnalysisNarrativeService narratives = new AnalysisNarrativeService(jdbc, objectMapper);
        service = new DeliverableService(jdbc, objectMapper, narratives, new PptxService());
        controller = new DeliverableController(service);
        createSchema();
        jdbc.update("INSERT INTO app_user(id) VALUES(1),(2),(99)");
        insertTask(TASK_ID, 1, "SUCCEEDED");
        insertEvidenceSteps(TASK_ID);
        authenticate(1, "USER");
    }

    @AfterEach
    void clearAuthentication() {
        AuthContext.clear();
    }

    @Test
    void htmlUsesRealEvidenceAndEscapesEveryTextContext() {
        DeliverableService.DeliverableView created = service.create(TASK_ID,
                "销售 <script>alert(\"title\")</script> & 分析", "HTML");
        DeliverableService.DownloadContent download = service.download(created.id());
        String html = new String(download.content(), StandardCharsets.UTF_8);

        assertThat(download.mediaType().toString()).isEqualTo("text/html;charset=UTF-8");
        assertThat(download.filename()).endsWith(".html").doesNotContain("<", ">", "\"", "\r", "\n");
        assertThat(html).startsWith("<!doctype html>")
                .contains("&lt;script&gt;alert(&quot;title&quot;)&lt;/script&gt; &amp; 分析")
                .contains("任务已完成，共持久化 3 个步骤")
                .contains("&lt;b&gt;华东&lt;/b&gt;")
                .contains("80.00%")
                .contains("SELECT region, revenue FROM sales WHERE region &lt;&gt; &#39;&#39;")
                .contains("/api/traces/" + TASK_ID + "#step-")
                .contains("/api/audit/" + TRACE_ID)
                .contains("仅覆盖已持久化数据")
                .contains("analysisMode=DETERMINISTIC_LOCAL")
                .contains("建议")
                .contains("局限");
        assertThat(html).doesNotContain("<script>alert", "<b>华东</b>");
    }

    @Test
    void markdownAndJsonContainTheSameGroundedFactsAndSafeMarkup() throws Exception {
        long markdownId = service.create(TASK_ID, "Markdown <script>alert('x')</script>", "MARKDOWN").id();
        String markdown = text(service.download(markdownId));
        assertThat(markdown).contains("# Markdown &lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;")
                .contains("| 维度 | 指标 | 实际值 | 贡献度 | 步骤 | Trace |")
                .contains("&lt;b&gt;华东&lt;/b&gt; | revenue | 80.0 | 80.00%")
                .contains("```sql\nSELECT region, revenue FROM sales")
                .contains("[证据链接](/api/traces/" + TASK_ID)
                .contains("任务步骤建议：复核区域差异")
                .contains("仅覆盖已持久化数据")
                .doesNotContain("<script>");

        long jsonId = service.create(TASK_ID, "JSON 交付", "json").id();
        DeliverableService.DownloadContent download = service.download(jsonId);
        JsonNode json = objectMapper.readTree(download.content());
        assertThat(download.mediaType().toString()).isEqualTo("application/json;charset=UTF-8");
        assertThat(json.path("taskId").asText()).isEqualTo(TASK_ID);
        assertThat(json.path("taskStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(json.path("summary").asText()).contains("销售下降 <script>alert('summary')</script>");
        assertThat(json.path("findings")).isNotEmpty();
        assertThat(json.path("dimensionContributions").get(0).path("dimension").asText()).isEqualTo("<b>华东</b>");
        assertThat(json.path("dimensionContributions").get(0).path("sharePercent").asDouble()).isEqualTo(80.0);
        assertThat(json.path("tables").get(0).path("rows").get(1).get(1).asInt()).isEqualTo(20);
        assertThat(json.path("evidence").get(0).path("sql").asText()).contains("SELECT region, revenue");
        assertThat(json.path("suggestions").toString()).contains("复核区域差异");
        assertThat(json.path("limitations").toString()).contains("不构成因果证明");
    }

    @Test
    void pptxIsReadableOoxmlWithFiveSlidesAndGroundedText() throws Exception {
        DeliverableService.DeliverableView created = service.create(TASK_ID, "区域销售深度分析", "PPTX");
        DeliverableService.DownloadContent download = service.download(created.id());
        byte[] bytes = download.content();

        assertThat(bytes).startsWith(new byte[] { 'P', 'K', 3, 4 });
        assertThat(download.mediaType().toString())
                .isEqualTo("application/vnd.openxmlformats-officedocument.presentationml.presentation");
        assertThat(download.filename()).isEqualTo("区域销售深度分析-" + created.id() + ".pptx");
        try (XMLSlideShow presentation = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            assertThat(presentation.getSlides()).hasSizeGreaterThanOrEqualTo(5);
            String allText = presentationText(presentation);
            assertThat(allText).contains("区域销售深度分析", "执行摘要", "贡献维度", "已验证发现与证据链接",
                    "建议、假设与局限", "<b>华东</b>", "80.00%", TRACE_ID, "SELECT region, revenue",
                    "复核区域差异", "不构成因果证明");
        }
    }

    @Test
    void controllerDownloadHasRealTypeLengthAndAttachmentFilename() {
        long id = service.create(TASK_ID, "下载 测试", "HTML").id();
        ResponseEntity<byte[]> response = controller.download(id);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("text/html;charset=UTF-8");
        assertThat(response.getHeaders().getContentLength()).isEqualTo(response.getBody().length);
        assertThat(response.getHeaders().getFirst("Content-Disposition")).contains("attachment", ".html");
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }

    @Test
    void ownershipAndAdminApplyToListCreateAndDownload() {
        long first = service.create(TASK_ID, "第一页", "JSON").id();
        service.create(TASK_ID, "第二页", "HTML");

        PageResponse<DeliverableService.DeliverableView> page = service.list(1, 1);
        assertThat(page.items()).hasSize(1);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.totalPages()).isEqualTo(2);
        assertThat(service.list(2, 1).items()).hasSize(1);
        assertThat(service.list(3, 1).items()).isEmpty();

        authenticate(2, "USER");
        assertThat(service.list(1, 20).items()).isEmpty();
        assertThatThrownBy(() -> service.download(first)).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.create(TASK_ID, "越权", "HTML")).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex.status()).isEqualTo(HttpStatus.FORBIDDEN));

        authenticate(99, "ADMIN");
        assertThat(service.list(1, 20).total()).isEqualTo(2);
        assertThat(text(service.download(first))).contains("第一页");
        assertThat(service.create(TASK_ID, "ADMIN 交付", "JSON").userId()).isEqualTo(99);
    }

    @Test
    void unfinishedOrEvidencelessTasksAreRejectedWithoutCreatingContent() {
        String running = "33333333-3333-3333-3333-333333333333";
        insertTask(running, 1, "RUNNING");
        insertEvidenceSteps(running);
        assertThatThrownBy(() -> service.create(running, "未完成", "HTML")).isInstanceOfSatisfying(ApiException.class,
                ex -> {
                    assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex).hasMessageContaining("仅已成功完成");
                });

        String noSteps = "44444444-4444-4444-4444-444444444444";
        insertTask(noSteps, 1, "SUCCEEDED");
        assertThatThrownBy(() -> service.create(noSteps, "无证据", "HTML")).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex).hasMessageContaining("真实步骤证据"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deliverable", Long.class)).isZero();
    }

    @Test
    void invalidFormatAndMissingTaskFailClosed() {
        assertThatThrownBy(() -> service.create(TASK_ID, "错误格式", "CSV")).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.create("55555555-5555-5555-5555-555555555555", "不存在", "HTML"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    private void createSchema() {
        jdbc.execute("CREATE TABLE app_user(id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE agent_task(id VARCHAR(36) PRIMARY KEY,user_id BIGINT NOT NULL,"
                + "domain_code VARCHAR(80) NOT NULL,question VARCHAR(2000) NOT NULL,status VARCHAR(30) NOT NULL,"
                + "summary CLOB,confidence DOUBLE)");
        jdbc.execute("CREATE TABLE agent_step(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "task_id VARCHAR(36) NOT NULL,sequence_no INT NOT NULL,step_type VARCHAR(40) NOT NULL,"
                + "title VARCHAR(200) NOT NULL,status VARCHAR(30) NOT NULL,output_json CLOB,sql_text CLOB,"
                + "trace_id VARCHAR(36),error_message VARCHAR(1000))");
        jdbc.execute("CREATE TABLE deliverable(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + "task_id VARCHAR(36),user_id BIGINT NOT NULL,title VARCHAR(200) NOT NULL,format VARCHAR(20) NOT NULL,"
                + "content CLOB,content_blob BLOB,mime_type VARCHAR(160) NOT NULL,status VARCHAR(30) NOT NULL,"
                + "evidence_json CLOB,created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
    }

    private void insertTask(String id, long userId, String status) {
        jdbc.update("INSERT INTO agent_task(id,user_id,domain_code,question,status,summary,confidence) "
                + "VALUES(?,?,?,?,?,?,?)", id, userId, "GLOBAL", "销售为何 <script>alert('question')</script>？",
                status, "销售下降 <script>alert('summary')</script>", 0.82);
    }

    private void insertEvidenceSteps(String taskId) {
        String queryOutput = "{\"stepId\":1,\"traceId\":\"" + TRACE_ID + "\","
                + "\"columns\":[\"region\",\"revenue\"],\"rows\":[[\"<b>华东</b>\",80],[\"华北\",20]],"
                + "\"rowCount\":2,\"totalRows\":2,\"truncated\":false}";
        jdbc.update("INSERT INTO agent_step(task_id,sequence_no,step_type,title,status,output_json,sql_text,trace_id) "
                + "VALUES(?,?,?,?,?,?,?,?)", taskId, 1, "DRILLDOWN", "区域 <script>alert('step')</script>",
                "COMPLETED", queryOutput, "SELECT region, revenue FROM sales WHERE region <> ''", TRACE_ID);
        jdbc.update("INSERT INTO agent_step(task_id,sequence_no,step_type,title,status,output_json) "
                + "VALUES(?,?,?,?,?,?)", taskId, 2, "DELIVERY", "结论与建议", "COMPLETED",
                "{\"conclusion\":\"区域结果已核验\",\"recommendations\":[\"复核区域差异\"],"
                        + "\"analysisMode\":\"DETERMINISTIC_LOCAL\",\"plannerMode\":\"LOCAL\","
                        + "\"warnings\":[\"仅覆盖已持久化数据\"],\"citations\":[{\"documentId\":9,\"chunkId\":3,"
                        + "\"source\":\"销售手册\",\"snippet\":\"原始定义\"}]}");
        jdbc.update("INSERT INTO agent_step(task_id,sequence_no,step_type,title,status,error_message) "
                + "VALUES(?,?,?,?,?,?)", taskId, 3, "SEMANTIC_QUERY", "原始查询失败", "FAILED", "safe error");
    }

    private void authenticate(long id, String role) {
        AuthContext.set(new AuthenticatedSession(new CurrentUser(id, "user" + id, "User " + id, role, "*"),
                "csrf", null));
    }

    private String text(DeliverableService.DownloadContent content) {
        return new String(content.content(), StandardCharsets.UTF_8);
    }

    private String presentationText(XMLSlideShow presentation) {
        StringBuilder text = new StringBuilder();
        for (XSLFSlide slide : presentation.getSlides()) {
            for (XSLFShape shape : slide.getShapes()) {
                if (shape instanceof XSLFTextShape textShape) {
                    text.append(textShape.getText()).append('\n');
                }
                else if (shape instanceof XSLFTable table) {
                    table.getRows().forEach(row -> row.getCells()
                            .forEach(cell -> text.append(cell.getText()).append('\n')));
                }
            }
        }
        return text.toString();
    }
}
