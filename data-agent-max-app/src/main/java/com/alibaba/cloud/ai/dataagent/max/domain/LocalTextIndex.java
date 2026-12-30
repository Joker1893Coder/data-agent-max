/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic, local-only text indexing. No model or network is involved. */
public final class LocalTextIndex {

    public static final int DIMENSIONS = 128;

    private static final int CHUNK_SIZE = 1200;

    private static final int CHUNK_OVERLAP = 160;

    private static final Pattern TOKEN = Pattern.compile("[\\p{IsHan}]+|[a-z0-9]+(?:[_-][a-z0-9]+)*");

    private LocalTextIndex() {
    }

    public static List<Chunk> chunks(String text) {
        String normalized = text == null ? "" : text.strip();
        if (normalized.isEmpty()) {
            return List.of();
        }
        List<Chunk> result = new ArrayList<>();
        int start = 0;
        while (start < normalized.length()) {
            int end = Math.min(normalized.length(), start + CHUNK_SIZE);
            if (end < normalized.length()) {
                int preferred = preferredBreak(normalized, start, end);
                if (preferred > start) {
                    end = preferred;
                }
            }
            String content = normalized.substring(start, end).strip();
            if (!content.isEmpty()) {
                List<String> tokens = tokens(content);
                result.add(new Chunk(content, tokens.size(), sha256(content), vectorJson(tokens)));
            }
            if (end >= normalized.length()) {
                break;
            }
            int next = Math.max(start + 1, end - CHUNK_OVERLAP);
            while (next < end && Character.isWhitespace(normalized.charAt(next))) {
                next++;
            }
            start = next;
        }
        return List.copyOf(result);
    }

    public static double[] vector(String text) {
        return vector(tokens(text));
    }

    public static List<String> tokens(String text) {
        String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT);
        Matcher matcher = TOKEN.matcher(normalized);
        List<String> tokens = new ArrayList<>();
        while (matcher.find()) {
            String value = matcher.group();
            if (!value.isEmpty() && Character.isLetter(value.charAt(0)) && value.codePointCount(0, value.length()) > 1
                    && value.chars().allMatch(LocalTextIndex::isHan)) {
                int[] characters = value.codePoints().toArray();
                if (characters.length == 1) {
                    tokens.add(value);
                }
                else {
                    for (int i = 0; i + 1 < characters.length; i++) {
                        tokens.add(new String(characters, i, 2));
                    }
                }
            }
            else {
                tokens.add(value);
            }
        }
        return tokens;
    }

    public static double cosine(double[] left, double[] right) {
        if (left == null || right == null || left.length != DIMENSIONS || right.length != DIMENSIONS) {
            return 0;
        }
        double value = 0;
        for (int i = 0; i < DIMENSIONS; i++) {
            value += left[i] * right[i];
        }
        return Math.max(-1, Math.min(1, value));
    }

    /** Query-token coverage; useful for Chinese bigrams and exact business terms. */
    public static double lexicalScore(List<String> queryTokens, List<String> documentTokens) {
        if (queryTokens.isEmpty() || documentTokens.isEmpty()) {
            return 0;
        }
        Map<String, Boolean> document = new LinkedHashMap<>();
        documentTokens.forEach(token -> document.put(token, true));
        Map<String, Boolean> matched = new LinkedHashMap<>();
        queryTokens.stream().filter(document::containsKey).forEach(token -> matched.put(token, true));
        long distinctQuery = queryTokens.stream().distinct().count();
        return distinctQuery == 0 ? 0 : (double) matched.size() / distinctQuery;
    }

    public static String sha256(String text) {
        StringBuilder value = new StringBuilder(64);
        for (byte item : digest(text)) {
            value.append(String.format(Locale.ROOT, "%02x", item));
        }
        return value.toString();
    }

    private static String vectorJson(List<String> tokens) {
        double[] vector = vector(tokens);
        StringBuilder json = new StringBuilder(DIMENSIONS * 8).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append(Double.toString(vector[i]));
        }
        return json.append(']').toString();
    }

    private static double[] vector(List<String> tokens) {
        double[] vector = new double[DIMENSIONS];
        for (String token : tokens) {
            byte[] hash = digest(token);
            int index = (hash[0] & 0xff) & (DIMENSIONS - 1);
            int sign = (hash[1] & 1) == 0 ? 1 : -1;
            vector[index] += sign;
        }
        double norm = 0;
        for (double value : vector) {
            norm += value * value;
        }
        if (norm > 0) {
            double divisor = Math.sqrt(norm);
            for (int i = 0; i < vector.length; i++) {
                vector[i] /= divisor;
            }
        }
        return vector;
    }

    private static int preferredBreak(String text, int start, int proposedEnd) {
        int minimum = Math.min(proposedEnd, start + CHUNK_SIZE / 2);
        for (int i = proposedEnd; i > minimum; i--) {
            char previous = text.charAt(i - 1);
            if (previous == '\n' || previous == '。' || previous == '；' || previous == ';') {
                return i;
            }
        }
        return proposedEnd;
    }

    private static boolean isHan(int character) {
        return Character.UnicodeScript.of(character) == Character.UnicodeScript.HAN;
    }

    private static byte[] digest(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record Chunk(String content, int tokenCount, String contentHash, String vectorJson) {
    }
}
