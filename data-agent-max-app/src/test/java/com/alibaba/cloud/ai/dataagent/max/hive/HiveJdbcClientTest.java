/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HiveJdbcClientTest {

    private static final String URL = "jdbc:hive2://cdh6.internal:10000/default";

    @Test
    void invokesRealDriverContractAndClosesConnection() {
        AtomicReference<Properties> captured = new AtomicReference<>();
        AtomicBoolean closed = new AtomicBoolean();
        FakeDriver driver = new FakeDriver((url, properties) -> {
            captured.set(properties);
            return connection(closed);
        });
        HiveJdbcClient client = new HiveJdbcClient(2, driver);
        HiveJdbcClient.ConnectionTestResult result = client.test(new HiveConnectionDetails(1, URL, "analyst",
                "top-secret", false));

        assertThat(result.success()).isTrue();
        assertThat(result.message()).contains("Apache Hive", "3.1.3-test");
        assertThat(captured.get().getProperty("user")).isEqualTo("analyst");
        assertThat(captured.get().getProperty("password")).isEqualTo("top-secret");
        assertThat(closed).isTrue();
    }

    @Test
    void failureNeverLeaksPasswordOrFullJdbcUrl() {
        FakeDriver driver = new FakeDriver((url, properties) -> {
            throw new SQLException("failed " + URL + ";password=top-secret;user=analyst secret=top-secret");
        });
        HiveJdbcClient.ConnectionTestResult result = new HiveJdbcClient(2, driver)
                .test(new HiveConnectionDetails(1, URL, "analyst", "top-secret", false));

        assertThat(result.success()).isFalse();
        assertThat(result.message()).doesNotContain("top-secret", "cdh6.internal", "user=analyst")
                .contains("******");
    }

    @Test
    void connectionAttemptHasCallerSideDeadline() {
        FakeDriver driver = new FakeDriver((url, properties) -> {
            Thread.sleep(5000);
            return connection(new AtomicBoolean());
        });
        long started = System.nanoTime();
        HiveJdbcClient.ConnectionTestResult result = new HiveJdbcClient(1, driver)
                .test(new HiveConnectionDetails(1, URL, "analyst", "top-secret", false));
        long elapsed = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("超过 1 秒");
        assertThat(elapsed).isLessThan(3000);
    }

    private static Connection connection(AtomicBoolean closed) {
        Object metadata = Proxy.newProxyInstance(HiveJdbcClientTest.class.getClassLoader(),
                new Class<?>[] { java.sql.DatabaseMetaData.class }, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getDatabaseProductName" -> "Apache Hive";
                    case "getDatabaseProductVersion" -> "3.1.3-test";
                    case "toString" -> "FakeHiveMetadata";
                    default -> defaultValue(method.getReturnType());
                });
        return (Connection) Proxy.newProxyInstance(HiveJdbcClientTest.class.getClassLoader(),
                new Class<?>[] { Connection.class }, (proxy, method, arguments) -> switch (method.getName()) {
                    case "isValid" -> true;
                    case "getMetaData" -> metadata;
                    case "close" -> {
                        closed.set(true);
                        yield null;
                    }
                    case "isClosed" -> closed.get();
                    case "toString" -> "FakeHiveConnection";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == double.class) {
            return 0D;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == char.class) {
            return (char) 0;
        }
        return null;
    }

    private static final class FakeDriver implements Driver {
        private final Connector connector;

        private FakeDriver(Connector connector) {
            this.connector = connector;
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            try {
                return connector.connect(url, info);
            }
            catch (SQLException exception) {
                throw exception;
            }
            catch (Exception exception) {
                throw new SQLException(exception);
            }
        }

        @Override
        public boolean acceptsURL(String url) {
            return url != null && url.startsWith("jdbc:hive2://");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 3;
        }

        @Override
        public int getMinorVersion() {
            return 1;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }

    @FunctionalInterface
    private interface Connector {
        Connection connect(String url, Properties properties) throws Exception;
    }
}
