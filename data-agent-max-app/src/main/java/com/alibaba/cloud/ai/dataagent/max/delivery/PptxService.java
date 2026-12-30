/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.delivery;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.springframework.stereotype.Service;

/** Creates real Office Open XML presentations using Apache POI. */
@Service
public class PptxService {

    private static final Color NAVY = new Color(24, 45, 75);

    private static final Color BLUE = new Color(38, 102, 171);

    private static final Color LIGHT = new Color(235, 242, 249);

    public byte[] generate(AnalysisNarrative narrative) {
        try (XMLSlideShow presentation = new XMLSlideShow(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            presentation.setPageSize(new Dimension(960, 540));
            titleSlide(presentation, narrative);
            summarySlide(presentation, narrative);
            contributionSlide(presentation, narrative);
            evidenceSlide(presentation, narrative);
            recommendationSlide(presentation, narrative);
            presentation.write(output);
            byte[] bytes = output.toByteArray();
            validate(bytes);
            return bytes;
        }
        catch (IOException | RuntimeException ex) {
            throw new IllegalStateException("PPTX 生成或可读性验证失败", ex);
        }
    }

    private void titleSlide(XMLSlideShow presentation, AnalysisNarrative narrative) {
        XSLFSlide slide = newSlide(presentation, "深度分析交付");
        text(slide, narrative.title(), 55, 125, 850, 100, 32, true, NAVY);
        text(slide, narrative.question(), 55, 240, 850, 90, 18, false, BLUE);
        text(slide, "任务：" + narrative.taskId() + "    域：" + narrative.domainCode(), 55, 370, 850, 35, 13,
                false, NAVY);
        text(slide, "来源：已完成 Agent 任务的真实步骤 / SQL / trace", 55, 415, 850, 35, 13, false, NAVY);
    }

    private void summarySlide(XMLSlideShow presentation, AnalysisNarrative narrative) {
        XSLFSlide slide = newSlide(presentation, "执行摘要");
        List<String> lines = new ArrayList<>();
        lines.add(narrative.summary());
        lines.add("已验证发现：" + narrative.findings().size() + " 条；证据：" + narrative.evidence().size()
                + " 条；结构化结果：" + narrative.tables().size() + " 组。");
        if (narrative.confidence() != null) {
            lines.add("任务持久化置信度：" + narrative.confidence());
        }
        textBlock(slide, lines, 50, 105, 860, 350, 16, NAVY);
    }

    private void contributionSlide(XMLSlideShow presentation, AnalysisNarrative narrative) {
        XSLFSlide slide = newSlide(presentation, "贡献维度（实际结果，不代表因果）");
        int count = Math.min(7, narrative.dimensionContributions().size());
        int rowCount = Math.max(2, count + 1);
        XSLFTable table = slide.createTable(rowCount, 5);
        table.setAnchor(new Rectangle(40, 105, 880, 330));
        table.setColumnWidth(0, 205);
        table.setColumnWidth(1, 175);
        table.setColumnWidth(2, 130);
        table.setColumnWidth(3, 120);
        table.setColumnWidth(4, 250);
        String[] headers = { "维度", "指标", "实际值", "贡献度", "步骤 / Trace" };
        for (int column = 0; column < headers.length; column++) {
            cell(table, 0, column, headers[column], true);
        }
        if (count == 0) {
            cell(table, 1, 0, "无可计算维度", false);
            cell(table, 1, 1, "未补造数据", false);
            cell(table, 1, 2, "—", false);
            cell(table, 1, 3, "—", false);
            cell(table, 1, 4, "详见局限与步骤证据", false);
        }
        for (int index = 0; index < count; index++) {
            AnalysisNarrative.DimensionContribution item = narrative.dimensionContributions().get(index);
            cell(table, index + 1, 0, item.dimension(), false);
            cell(table, index + 1, 1, item.metric(), false);
            cell(table, index + 1, 2, Double.toString(item.value()), false);
            cell(table, index + 1, 3, item.sharePercent() == null ? "不适用"
                    : String.format(Locale.ROOT, "%.2f%%", item.sharePercent()), false);
            cell(table, index + 1, 4, "步骤 " + item.stepId() + " / " + nullText(item.traceId()), false);
        }
        text(slide, "贡献度仅按已展示实际行的第二列数值计算；完整数据与口径请查看证据和局限。", 45, 465, 870, 35,
                12, false, NAVY);
    }

    private void evidenceSlide(XMLSlideShow presentation, AnalysisNarrative narrative) {
        XSLFSlide slide = newSlide(presentation, "已验证发现与证据链接");
        List<String> lines = new ArrayList<>();
        int count = Math.min(4, narrative.evidence().size());
        for (int index = 0; index < count; index++) {
            AnalysisNarrative.Evidence item = narrative.evidence().get(index);
            lines.add("步骤 " + item.stepId() + " · " + item.stepType() + " · " + item.title() + " ["
                    + item.status() + "]");
            lines.add("Trace: " + nullText(item.traceId()) + "  " + String.join(" | ", item.links()));
            if (item.sql() != null && !item.sql().isBlank()) {
                lines.add("SQL: " + truncate(item.sql(), 350));
            }
            for (AnalysisNarrative.DocumentCitation citation : item.documentCitations()) {
                lines.add("文档证据: " + nullText(citation.source()) + " / chunk " + nullText(citation.chunkId())
                        + " " + nullText(citation.excerpt()));
            }
        }
        if (narrative.evidence().size() > count) {
            lines.add("其余 " + (narrative.evidence().size() - count) + " 条证据保留在 HTML / JSON 交付中。");
        }
        textBlock(slide, lines, 45, 95, 870, 390, 11, NAVY);
    }

    private void recommendationSlide(XMLSlideShow presentation, AnalysisNarrative narrative) {
        XSLFSlide slide = newSlide(presentation, "建议、假设与局限");
        List<String> lines = new ArrayList<>();
        narrative.suggestions().stream().limit(5).forEach(item -> lines.add("建议：" + item));
        narrative.limitations().stream().limit(7).forEach(item -> lines.add("局限：" + item));
        textBlock(slide, lines, 45, 95, 870, 395, 12, NAVY);
    }

    private XSLFSlide newSlide(XMLSlideShow presentation, String title) {
        XSLFSlide slide = presentation.createSlide();
        text(slide, title, 40, 25, 880, 55, 25, true, NAVY);
        text(slide, "DATA AGENT MAX · V4", 40, 505, 400, 20, 9, false, BLUE);
        return slide;
    }

    private void text(XSLFSlide slide, String value, int x, int y, int width, int height, int fontSize,
            boolean bold, Color color) {
        textBlock(slide, List.of(value == null ? "" : value), x, y, width, height, fontSize, bold, color);
    }

    private void textBlock(XSLFSlide slide, List<String> values, int x, int y, int width, int height, int fontSize,
            Color color) {
        textBlock(slide, values, x, y, width, height, fontSize, false, color);
    }

    private void textBlock(XSLFSlide slide, List<String> values, int x, int y, int width, int height, int fontSize,
            boolean bold, Color color) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle(x, y, width, height));
        for (String value : values) {
            XSLFTextParagraph paragraph = box.addNewTextParagraph();
            paragraph.setSpaceAfter(6D);
            XSLFTextRun run = paragraph.addNewTextRun();
            run.setText(cleanXml(truncate(value, 2500)));
            run.setFontSize((double) fontSize);
            run.setBold(bold);
            run.setFontColor(color);
            run.setFontFamily("Microsoft YaHei");
        }
    }

    private void cell(XSLFTable table, int rowIndex, int columnIndex, String value, boolean header) {
        XSLFTableRow row = table.getRows().get(rowIndex);
        XSLFTableCell cell = row.getCells().get(columnIndex);
        cell.setText(cleanXml(truncate(value, 500)));
        cell.setFillColor(header ? BLUE : LIGHT);
        for (XSLFTextParagraph paragraph : cell.getTextParagraphs()) {
            for (XSLFTextRun run : paragraph.getTextRuns()) {
                run.setFontSize(header ? 12D : 10D);
                run.setBold(header);
                run.setFontColor(header ? Color.WHITE : NAVY);
                run.setFontFamily("Microsoft YaHei");
            }
        }
    }

    private void validate(byte[] bytes) throws IOException {
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4) {
            throw new IOException("POI 未返回 OOXML ZIP 内容");
        }
        try (XMLSlideShow readable = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            if (readable.getSlides().size() < 5) {
                throw new IOException("PPTX 幻灯片数量不足");
            }
        }
    }

    private String cleanXml(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder result = new StringBuilder(value.length());
        value.codePoints().forEach(codePoint -> {
            if (codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD
                    || codePoint >= 0x20 && codePoint <= 0xD7FF
                    || codePoint >= 0xE000 && codePoint <= 0xFFFD
                    || codePoint >= 0x10000 && codePoint <= 0x10FFFF) {
                result.appendCodePoint(codePoint);
            }
        });
        return result.toString();
    }

    private String truncate(String value, int maximum) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximum ? value : value.substring(0, maximum) + "…";
    }

    private String nullText(String value) {
        return value == null || value.isBlank() ? "未记录" : value;
    }
}
