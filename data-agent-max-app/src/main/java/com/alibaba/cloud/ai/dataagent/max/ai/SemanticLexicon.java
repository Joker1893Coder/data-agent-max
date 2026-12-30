/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared Chinese/English analytics aliases and lightweight lexical matching. */
final class SemanticLexicon {

    static final String REVENUE = "revenue";
    static final String ORDERS = "orders";
    static final String AOV = "aov";
    static final String GROSS_MARGIN = "grossMargin";
    static final String DISCOUNT = "discount";
    static final String REPEAT_PURCHASE = "repeatPurchase";
    static final String CHANNEL = "channel";
    static final String REGION = "region";
    static final String CATEGORY = "category";
    static final String MONTH = "month";
    static final String TARGET = "target";
    static final String CAMPAIGN = "campaign";

    private static final Pattern ASCII_WORD = Pattern.compile("[a-z0-9]+");
    private static final Pattern HAN_RUN = Pattern.compile("[\\p{IsHan}]+");

    private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();

    static {
        ALIASES.put(REVENUE, List.of("销售额", "销售总额", "销售收入", "营收", "营业收入", "净销售额", "营业额",
                "实收", "revenue", "net sales", "sales"));
        ALIASES.put(ORDERS, List.of("订单量", "订单数", "订单总数", "订单笔数", "下单量", "成交量", "orders",
                "order count"));
        ALIASES.put(AOV, List.of("客单价", "平均订单金额", "订单均价", "单均金额", "aov",
                "average order value"));
        ALIASES.put(GROSS_MARGIN, List.of("毛利", "毛利率", "毛利额", "gross margin", "gross profit"));
        ALIASES.put(DISCOUNT, List.of("折扣", "折扣率", "优惠率", "让利", "discount", "discount rate"));
        ALIASES.put(REPEAT_PURCHASE, List.of("复购", "复购率", "重复购买", "回头客", "repeat purchase",
                "repurchase"));
        ALIASES.put(CHANNEL, List.of("渠道", "销售渠道", "线上", "门店", "channel"));
        ALIASES.put(REGION, List.of("地区", "区域", "大区", "region"));
        ALIASES.put(CATEGORY, List.of("品类", "类别", "类目", "category"));
        ALIASES.put(MONTH, List.of("月份", "月度", "每月", "按月", "month", "monthly"));
        ALIASES.put(TARGET, List.of("目标", "达成率", "完成率", "target", "completion"));
        ALIASES.put(CAMPAIGN, List.of("营销", "活动", "推广", "campaign", "roi", "ctr", "cpc", "cpa"));
    }

    private SemanticLexicon() {
    }

    static boolean has(String text, String concept) {
        return containsAny(text, ALIASES.getOrDefault(concept, List.of()));
    }

    static boolean containsAny(String text, String... terms) {
        return containsAny(text, List.of(terms));
    }

    static boolean containsAny(String text, List<String> terms) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String term : terms) {
            if (lower.contains(term.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    static int relevance(String question, String candidate) {
        if (question == null || question.isBlank() || candidate == null) {
            return 0;
        }
        Set<String> queryTokens = tokens(question);
        Set<String> candidateTokens = tokens(candidate);
        int score = 0;
        for (String token : queryTokens) {
            if (candidateTokens.contains(token)) {
                score += token.length() > 8 ? 3 : 1;
            }
        }
        String lowerQuestion = question.toLowerCase(Locale.ROOT);
        String lowerCandidate = candidate.toLowerCase(Locale.ROOT);
        for (List<String> aliases : ALIASES.values()) {
            for (String alias : aliases) {
                String lowerAlias = alias.toLowerCase(Locale.ROOT);
                if (lowerQuestion.contains(lowerAlias) && lowerCandidate.contains(lowerAlias)) {
                    score += Math.max(3, Math.min(10, alias.length()));
                }
            }
        }
        return score;
    }

    static String promptText() {
        StringBuilder text = new StringBuilder();
        ALIASES.forEach((concept, aliases) -> text.append("- ").append(concept).append(": ")
                .append(String.join(" / ", aliases)).append('\n'));
        return text.toString();
    }

    private static Set<String> tokens(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        Set<String> tokens = new HashSet<>();
        Matcher ascii = ASCII_WORD.matcher(lower);
        while (ascii.find()) {
            if (ascii.group().length() >= 2) {
                tokens.add(ascii.group());
            }
        }
        Matcher han = HAN_RUN.matcher(lower);
        while (han.find()) {
            String run = han.group();
            if (run.length() <= 3) {
                tokens.add(run);
            }
            for (int i = 0; i + 1 < run.length(); i++) {
                tokens.add(run.substring(i, i + 2));
            }
        }
        return tokens;
    }

}
