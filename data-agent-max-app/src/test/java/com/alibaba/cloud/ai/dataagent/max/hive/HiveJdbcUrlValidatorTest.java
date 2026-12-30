/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HiveJdbcUrlValidatorTest {

    @Test
    void acceptsBoundedCdhConnectionShapes() {
        HiveJdbcUrlValidator.ParsedUrl plain = HiveJdbcUrlValidator.parse("jdbc:hive2://cdh6.internal/warehouse");
        assertThat(plain.host()).isEqualTo("cdh6.internal");
        assertThat(plain.port()).isEqualTo(10000);
        assertThat(plain.database()).isEqualTo("warehouse");

        HiveJdbcUrlValidator.validate("jdbc:hive2://cdh6.internal:10000/warehouse;transportMode=http;"
                + "httpPath=cliservice;ssl=true;principal=hive/cdh6.internal@EXAMPLE.COM;"
                + "auth=kerberos;sasl.qop=auth-conf");
        HiveJdbcUrlValidator.validate("jdbc:hive2://127.0.0.1:10001/default;auth=noSasl");
    }

    @Test
    void rejectsCredentialInjectionAmbiguousAuthoritiesAndUnsafeParameters() {
        List<String> attacks = List.of(
                "jdbc:hive2://host:10000/default;password=secret",
                "jdbc:hive2://host:10000/default;pwd=secret",
                "jdbc:hive2://host:10000/default;trustStorePassword=secret",
                "jdbc:hive2://host:10000/default?password=secret",
                "jdbc:hive2://user:secret@host:10000/default",
                "jdbc:hive2://host:10000,host2:10000/default",
                "jdbc:hive2://host:10000/default%3Bpassword%3Dsecret",
                "jdbc:hive2://host:10000/default;INIT=RUNSCRIPT FROM 'http://evil'",
                "jdbc:hive2://host:10000/default;allowMultiQueries=true",
                "jdbc:hive2://host:10000/default;ssl=maybe",
                "jdbc:hive2://host:10000/default;ssl=true;SSL=false",
                "jdbc:hive2://host:10000/default#@evil",
                "jdbc:hive2://host:10000/default;httpPath=../../admin",
                "jdbc:hive2://host:10000/default;principal=not-a-principal",
                "jdbc:hive2://host:99999/default",
                "jdbc:hive2://999.1.1.1:10000/default",
                "jdbc:hive2://host:10000/database;DROP",
                "jdbc:hive2://host:10000/db-name",
                "jdbc:mysql://host:10000/default",
                " jdbc:hive2://host:10000/default");
        assertThat(attacks).allSatisfy(url -> assertThatThrownBy(() -> HiveJdbcUrlValidator.validate(url))
                .isInstanceOf(ApiException.class));
        assertThatThrownBy(() -> HiveJdbcUrlValidator.validate(null)).isInstanceOf(ApiException.class);
    }

    @Test
    void identifiersAreStrictAndIndependentFromSqlQuoting() {
        assertThat(HiveJdbcUrlValidator.identifier("valid_table_01", "表", 200)).isEqualTo("valid_table_01");
        assertThatThrownBy(() -> HiveJdbcUrlValidator.identifier("x`;DROP TABLE x;--", "表", 200))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> HiveJdbcUrlValidator.identifier("1table", "表", 200))
                .isInstanceOf(ApiException.class);
    }
}
