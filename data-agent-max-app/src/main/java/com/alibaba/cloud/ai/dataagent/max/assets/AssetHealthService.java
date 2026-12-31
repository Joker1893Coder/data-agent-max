/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.assets;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

/** Deterministic asset health scoring with explicit evidence and no ERROR suppression. */
@Service
public class AssetHealthService {

    public HealthScore calculate(HealthInput input) {
        double quality = qualityScore(input);
        int qualityRules = input.qualityPass() + input.qualityFail() + input.qualityErrors() + input.qualityNotRun();
        String qualityExplanation;
        if (qualityRules == 0) {
            qualityExplanation = input.sourceQualityScore() == null
                    ? "未配置质量规则，也没有来源质量分；未知质量按中性 50 分计，不代表质量已通过"
                    : "未配置质量规则，以来源系统提供的质量分为依据";
        }
        else {
            qualityExplanation = "质量规则 PASS=" + input.qualityPass() + ", FAIL=" + input.qualityFail()
                    + ", ERROR=" + input.qualityErrors() + ", NOT_RUN=" + input.qualityNotRun()
                    + "；FAIL/ERROR 按 0 分、未执行按 50 分计入";
        }

        int metadataFields = 0;
        if (hasText(input.description())) {
            metadataFields++;
        }
        if (hasText(input.domainCode())) {
            metadataFields++;
        }
        if (hasText(input.tags())) {
            metadataFields++;
        }
        double metadata = metadataFields * 100.0 / 3.0;
        double ownership = hasText(input.owner()) ? 100 : 0;
        String certification = input.certification() == null ? "UNCERTIFIED"
                : input.certification().trim().toUpperCase(Locale.ROOT);
        double certificationScore = switch (certification) {
            case "CERTIFIED" -> 100;
            case "IN_REVIEW", "PENDING" -> 50;
            default -> 0;
        };
        double issues = Math.max(0, 100 - input.openIssues() * 10 - input.criticalOpenIssues() * 20);

        List<HealthComponent> components = new ArrayList<>();
        components.add(component("QUALITY", 45, quality, qualityExplanation));
        components.add(component("METADATA", 15, metadata,
                "描述、数据域、标签三项完整度，当前完整 " + metadataFields + "/3"));
        components.add(component("OWNERSHIP", 15, ownership,
                ownership == 100 ? "已登记资产负责人" : "缺少资产负责人"));
        components.add(component("CERTIFICATION", 15, certificationScore,
                "认证状态 " + certification + "；CERTIFIED=100，IN_REVIEW/PENDING=50，其余=0"));
        components.add(component("ISSUES", 10, issues, "未决问题 " + input.openIssues() + " 个，其中严重/高危 "
                + input.criticalOpenIssues() + " 个；每个未决扣 10 分、严重/高危额外扣 20 分"));

        double raw = Math.min(100, components.stream().mapToDouble(HealthComponent::contribution).sum());
        double score = input.qualityErrors() > 0 ? Math.min(59.99, raw) : raw;
        String status;
        if (input.qualityErrors() > 0) {
            status = "ERROR";
        }
        else if (input.criticalOpenIssues() > 0) {
            status = "CRITICAL";
        }
        else if (input.qualityFail() > 0) {
            status = "DEGRADED";
        }
        else if (qualityRules > 0 && input.qualityNotRun() == qualityRules) {
            status = "UNKNOWN";
        }
        else {
            status = "HEALTHY";
        }
        return new HealthScore(round(score), round(quality), status, input.qualityErrors(),
                List.copyOf(input.qualityErrorMessages()), List.copyOf(components));
    }

    private static double qualityScore(HealthInput input) {
        int rules = input.qualityPass() + input.qualityFail() + input.qualityErrors() + input.qualityNotRun();
        if (rules == 0) {
            return input.sourceQualityScore() == null ? 50 : clamp(input.sourceQualityScore());
        }
        return clamp((input.qualityPass() * 100.0 + input.qualityNotRun() * 50.0) / rules);
    }

    private static HealthComponent component(String code, int weight, double score, String explanation) {
        double bounded = clamp(score);
        return new HealthComponent(code, weight, round(bounded), round(bounded * weight / 100.0), explanation);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static double clamp(double value) {
        if (!Double.isFinite(value)) {
            return 0;
        }
        return Math.max(0, Math.min(100, value));
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    public record HealthInput(String owner, String domainCode, String tags, String description, String certification,
            Double sourceQualityScore, int qualityPass, int qualityFail, int qualityErrors, int qualityNotRun,
            List<String> qualityErrorMessages, long openIssues, long criticalOpenIssues) {
        public HealthInput {
            qualityErrorMessages = qualityErrorMessages == null ? List.of() : List.copyOf(qualityErrorMessages);
        }
    }

    public record HealthComponent(String code, int weight, double score, double contribution, String explanation) {
    }

    public record HealthScore(double score, double qualityScore, String status, long qualityErrorCount,
            List<String> errors, List<HealthComponent> components) {
    }
}
