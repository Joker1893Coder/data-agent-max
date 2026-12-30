/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;

/** Strict parser for the small, explicitly supported HiveServer2 JDBC URL subset. */
public final class HiveJdbcUrlValidator {

    private static final String PREFIX = "jdbc:hive2://";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static final Pattern HOST_LABEL = Pattern.compile(
            "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");

    private static final Pattern PRINCIPAL = Pattern.compile(
            "[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+@[A-Za-z0-9_.-]+");

    private HiveJdbcUrlValidator() {
    }

    /** Validate a URL without resolving DNS or opening a socket. */
    public static void validate(String jdbcUrl) {
        parse(jdbcUrl);
    }

    public static ParsedUrl parse(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.length() > 1000 || !jdbcUrl.startsWith(PREFIX)) {
            throw bad("Hive JDBC URL 必须以 jdbc:hive2:// 开头且长度不超过 1000");
        }
        if (jdbcUrl.chars().anyMatch(ch -> Character.isWhitespace(ch) || Character.isISOControl(ch))
                || jdbcUrl.indexOf('%') >= 0 || jdbcUrl.indexOf('\\') >= 0 || jdbcUrl.indexOf('#') >= 0
                || jdbcUrl.indexOf('?') >= 0) {
            throw bad("Hive JDBC URL 不得包含空白、编码字符、反斜杠、查询串或片段");
        }
        final URI uri;
        try {
            uri = new URI("hive2://" + jdbcUrl.substring(PREFIX.length()));
        }
        catch (URISyntaxException exception) {
            throw bad("Hive JDBC URL 格式不正确");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawAuthority().indexOf(',') >= 0) {
            throw bad("Hive JDBC URL 仅允许一个明确主机，且不得在地址中携带用户信息");
        }
        String host = uri.getHost();
        validateHost(host);
        int port = uri.getPort() == -1 ? 10000 : uri.getPort();
        if (port < 1 || port > 65535) {
            throw bad("Hive JDBC 端口必须在 1 到 65535 之间");
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/")) {
            throw bad("Hive JDBC URL 必须明确数据库名");
        }
        String[] sections = rawPath.substring(1).split(";", -1);
        String database = identifier(sections[0], "数据库", 160);
        Set<String> keys = new HashSet<>();
        for (int index = 1; index < sections.length; index++) {
            String section = sections[index];
            int equals = section.indexOf('=');
            if (equals <= 0 || equals != section.lastIndexOf('=') || equals == section.length() - 1) {
                throw bad("Hive JDBC 参数必须使用唯一的 key=value 形式");
            }
            String key = section.substring(0, equals);
            String normalized = key.toLowerCase(Locale.ROOT);
            String value = section.substring(equals + 1);
            if (!keys.add(normalized)) {
                throw bad("Hive JDBC 参数不得重复");
            }
            if (normalized.contains("pass") || normalized.equals("pwd") || normalized.contains("secret")
                    || normalized.contains("credential")) {
                throw bad("密码和凭据必须放在加密密码字段中，不得写入 JDBC URL");
            }
            validateParameter(normalized, value);
        }
        return new ParsedUrl(host, port, database);
    }

    public static String identifier(String value, String label, int maximumLength) {
        if (value == null || value.length() > maximumLength || !IDENTIFIER.matcher(value).matches()) {
            throw bad(label + "标识符仅允许字母、数字、下划线，且须以字母或下划线开头");
        }
        return value;
    }

    private static void validateHost(String host) {
        if (host.length() > 253 || host.startsWith("[") || host.endsWith("]")) {
            if (host.startsWith("[") && host.endsWith("]")
                    && host.substring(1, host.length() - 1).matches("[0-9A-Fa-f:.]+")) {
                return;
            }
            throw bad("Hive 主机名格式不正确");
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (!HOST_LABEL.matcher(label).matches()) {
                throw bad("Hive 主机名格式不正确");
            }
        }
        if (host.matches("[0-9.]+")) {
            for (String octet : labels) {
                if (octet.length() > 3 || Integer.parseInt(octet) > 255) {
                    throw bad("Hive IPv4 地址格式不正确");
                }
            }
        }
    }

    private static void validateParameter(String key, String value) {
        boolean valid = switch (key) {
            case "ssl" -> value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false");
            case "transportmode" -> value.equalsIgnoreCase("binary") || value.equalsIgnoreCase("http");
            case "httppath" -> value.length() <= 100 && value.matches("[A-Za-z0-9_./-]+")
                    && !value.contains("..") && !value.contains("//");
            case "principal" -> value.length() <= 300 && PRINCIPAL.matcher(value).matches();
            case "auth" -> value.equalsIgnoreCase("noSasl") || value.equalsIgnoreCase("simple")
                    || value.equalsIgnoreCase("kerberos");
            case "sasl.qop" -> value.equals("auth") || value.equals("auth-int") || value.equals("auth-conf");
            default -> false;
        };
        if (!valid) {
            throw bad("Hive JDBC URL 包含未允许或不安全的连接参数");
        }
    }

    private static ApiException bad(String message) {
        return ApiException.badRequest(message);
    }

    public record ParsedUrl(String host, int port, String database) {
    }
}
