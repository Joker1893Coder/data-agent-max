/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.hive;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Internal credentials used only at the JDBC boundary. */
public record HiveConnectionDetails(long id, String jdbcUrl, String username,
        @JsonIgnore String password, boolean demo) {

    @Override
    public String toString() {
        return "HiveConnectionDetails[id=" + id + ", jdbcUrl=" + jdbcUrl + ", username=" + username
                + ", passwordConfigured=" + (password != null && !password.isBlank()) + ", demo=" + demo + "]";
    }
}
