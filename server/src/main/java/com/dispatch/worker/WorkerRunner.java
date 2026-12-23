package com.dispatch.worker;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobResult;
import com.dispatch.jobs.JobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
@Profile("worker & !test")
public class WorkerRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkerRunner.class);
    private final JobStore store;
    private final String workerId = UUID.randomUUID().toString();

    public WorkerRunner(JobStore store) {
        this.store = store;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("Worker {} started", workerId);
        while (!Thread.currentThread().isInterrupted()) {
            try {
                store.maintain();
                Optional<Job> claimed = store.claim(workerId);
                if (claimed.isEmpty()) {
                    pause();
                    continue;
                }
                Job job = claimed.get();
                // Milestone 1 has only a demonstration handler; no external side effects.
                log.info("Processing demo job {}", job.id());
                log.info("Job {} completion: {}", job.id(),
                        store.finish(job.id(), job.leaseNumber(), JobResult.success()));
            } catch (RuntimeException exception) {
                log.error("Worker {} failed", workerId, exception);
                pause();
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(250);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
