/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.automation;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded scheduler. Claiming advances nextRunAt atomically before any query executes. */
@Component
public class ScheduledWorker {

    private static final Logger log = LoggerFactory.getLogger(ScheduledWorker.class);

    private final SkillService skills;

    private final int batchSize;

    private final AtomicBoolean polling = new AtomicBoolean();

    public ScheduledWorker(SkillService skills, @Value("${max.automation.poll-size:50}") int batchSize) {
        this.skills = skills;
        this.batchSize = Math.max(1, Math.min(200, batchSize));
    }

    @Scheduled(fixedDelayString = "${max.automation.poll-interval-ms:10000}",
            initialDelayString = "${max.automation.initial-delay-ms:10000}")
    public void poll() {
        pollNow();
    }

    /** Returns the number of newly claimed and executed runs. */
    public int pollNow() {
        if (!polling.compareAndSet(false, true)) {
            return 0;
        }
        try {
            List<SkillService.ScheduledSkill> due = skills.findDue(batchSize);
            int executed = 0;
            for (SkillService.ScheduledSkill candidate : due) {
                if (!skills.claimScheduled(candidate)) {
                    continue;
                }
                try {
                    if (skills.runScheduled(candidate.id()) != null) {
                        executed++;
                    }
                }
                catch (RuntimeException exception) {
                    // Do not leak configuration, SQL or credentials into scheduler logs.
                    log.warn("Scheduled skill run failed safely: {}", AutomationAccess.safeError(exception));
                }
            }
            return executed;
        }
        finally {
            polling.set(false);
        }
    }

}
