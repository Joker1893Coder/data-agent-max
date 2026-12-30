/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Executes real java.sql.Driver calls with a caller-side deadline and guaranteed late-close. */
@Component
public class HiveJdbcClient {

    private final int timeoutSeconds;

    private final Driver driverOverride;

    @Autowired
    public HiveJdbcClient(@Value("${max.hive.jdbc-timeout-seconds:8}") int timeoutSeconds) {
        this(timeoutSeconds, null);
    }

    HiveJdbcClient(int timeoutSeconds, Driver driverOverride) {
        if (timeoutSeconds < 1 || timeoutSeconds > 60) {
            throw new IllegalArgumentException("Hive JDBC timeout must be between 1 and 60 seconds");
        }
        this.timeoutSeconds = timeoutSeconds;
        this.driverOverride = driverOverride;
    }

    public ConnectionTestResult test(HiveConnectionDetails details) {
        long started = System.nanoTime();
        try {
            String product = withConnection(details, connection -> {
                if (!connection.isValid(Math.min(5, timeoutSeconds))) {
                    throw new SQLException("Hive connection validity check returned false");
                }
                return connection.getMetaData().getDatabaseProductName() + " "
                        + connection.getMetaData().getDatabaseProductVersion();
            });
            return new ConnectionTestResult(true, "HiveServer2 JDBC 只读连接正常：" + product,
                    elapsedMillis(started));
        }
        catch (RuntimeException exception) {
            return new ConnectionTestResult(false, safeMessage(exception, details.password()), elapsedMillis(started));
        }
    }

    public <T> T withConnection(HiveConnectionDetails details, ConnectionWork<T> work) {
        HiveJdbcUrlValidator.validate(details.jdbcUrl());
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "hive-jdbc-" + details.id());
            thread.setDaemon(true);
            return thread;
        });
        Future<T> future = executor.submit(() -> {
            Connection connection = null;
            try {
                Driver driver = hiveDriver(details.jdbcUrl());
                Properties properties = new Properties();
                if (details.username() != null && !details.username().isBlank()) {
                    properties.setProperty("user", details.username());
                }
                if (details.password() != null && !details.password().isBlank()) {
                    properties.setProperty("password", details.password());
                }
                connection = driver.connect(details.jdbcUrl(), properties);
                if (connection == null) {
                    throw new SQLException("Hive driver declined the validated URL");
                }
                if (Thread.currentThread().isInterrupted()) {
                    throw new SQLException("Hive JDBC operation interrupted");
                }
                connection.setReadOnly(true);
                return work.run(connection);
            }
            finally {
                if (connection != null) {
                    try {
                        connection.close();
                    }
                    catch (SQLException ignored) {
                        // Preserve the primary result/failure; this close is best effort.
                    }
                }
            }
        });
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        }
        catch (TimeoutException exception) {
            future.cancel(true);
            throw new HiveJdbcException("Hive JDBC 操作超过 " + timeoutSeconds + " 秒时限", exception);
        }
        catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new HiveJdbcException("Hive JDBC 操作已中断", exception);
        }
        catch (ExecutionException exception) {
            throw new HiveJdbcException("Hive JDBC 操作失败", exception.getCause());
        }
        finally {
            executor.shutdownNow();
        }
    }

    /** Sanitize both driver text and the actual secret; never expose the full JDBC URL. */
    public static String safeMessage(Throwable throwable, String password) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String text = current.getMessage();
        String outer = throwable.getMessage();
        if (outer != null && (outer.contains("超过") || outer.contains("中断"))) {
            text = outer;
        }
        if (text == null || text.isBlank()) {
            text = "连接失败或元数据读取失败";
        }
        if (password != null && !password.isBlank()) {
            text = text.replace(password, "******");
        }
        text = text.replaceAll("(?i)jdbc:hive2://[^\\s;]+(?:;[^\\s]*)?", "jdbc:hive2://******")
                .replaceAll("(?i)(password|pwd|pass|secret|credential)\\s*=\\s*[^;\\s]+", "$1=******")
                .replaceAll("(?i)(user(name)?)\\s*=\\s*[^;\\s]+", "$1=******");
        text = text.replaceAll("[\\p{Cntrl}]", " ");
        return "Hive JDBC 失败：" + text.substring(0, Math.min(400, text.length()));
    }

    private Driver hiveDriver(String url) throws SQLException {
        if (driverOverride != null) {
            return driverOverride;
        }
        // JDBC 4 service discovery loads the real Hive driver; tests may register a local java.sql.Driver.
        return DriverManager.getDriver(url);
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    @FunctionalInterface
    public interface ConnectionWork<T> {
        T run(Connection connection) throws Exception;
    }

    public record ConnectionTestResult(boolean success, String message, long latencyMs) {
    }

    public static class HiveJdbcException extends RuntimeException {
        public HiveJdbcException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
