package com.dispatch.jobs;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@Profile("api & !test")
public class SchedulerMaintenance {
    private static final Logger log = LoggerFactory.getLogger(SchedulerMaintenance.class);
    private final JobStore store;

    public SchedulerMaintenance(JobStore store) {
        this.store = store;
    }

    @Scheduled(fixedDelay = 500)
    public void tick() {
        try {
            store.maintain();
        } catch (RuntimeException exception) {
            log.error("Scheduler maintenance failed", exception);
        }
    }
}
