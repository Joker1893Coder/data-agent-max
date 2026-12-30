/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

/** Narrow transport seam; configuration-required and dry-run paths never invoke it. */
public interface NotificationHttpClient {

    HttpResult post(URI endpoint, String jsonBody, String secret, Duration requestTimeout)
            throws IOException, InterruptedException;

    record HttpResult(int statusCode) {
    }

}
