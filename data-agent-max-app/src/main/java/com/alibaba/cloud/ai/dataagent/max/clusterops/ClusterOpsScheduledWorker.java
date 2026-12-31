/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.clusterops;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims due inspections atomically; scheduled reports never trigger remote collection. */
@Component
public class ClusterOpsScheduledWorker {

    private static final Logger log = LoggerFactory.getLogger(ClusterOpsScheduledWorker.class);

    private final ClusterOpsService operations;

    private final int batchSize;

    private final AtomicBoolean polling = new AtomicBoolean();

    public ClusterOpsScheduledWorker(ClusterOpsService operations,
            @Value("${max.cluster-ops.poll-size:50}") int batchSize) {
        this.operations = operations;
        this.batchSize = Math.max(1, Math.min(200, batchSize));
    }

    @Scheduled(fixedDelayString = "${max.cluster-ops.poll-interval-ms:15000}",
            initialDelayString = "${max.cluster-ops.initial-delay-ms:15000}")
    public void poll() {
        pollNow();
    }

    /** Returns the number of newly claimed due timestamps processed by this poll. */
    public int pollNow() {
        if (!this.polling.compareAndSet(false, true)) {
            return 0;
        }
        try {
            List<ClusterOpsService.ScheduledInspection> due = this.operations.findDue(this.batchSize);
            int processed = 0;
            for (ClusterOpsService.ScheduledInspection candidate : due) {
                if (!this.operations.claimScheduled(candidate)) {
                    continue;
                }
                try {
                    this.operations.runScheduled(candidate);
                    processed++;
                }
                catch (RuntimeException exception) {
                    // Never log URLs, credentials, metric payloads or arbitrary exception text.
                    log.warn("Scheduled cluster inspection failed safely for cluster {}", candidate.clusterId());
                }
            }
            return processed;
        }
        finally {
            this.polling.set(false);
        }
    }

}
