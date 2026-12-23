package com.dispatch.worker;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Profile("worker & !test")
public class WorkerRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkerRunner.class);
    private final WorkerRegistry workers;
    private final JobStore jobs;

    public WorkerRunner(WorkerRegistry workers, JobStore jobs) {
        this.workers = workers;
        this.jobs = jobs;
    }

    @Override
    public void run(ApplicationArguments args) {
        String id = UUID.randomUUID().toString();
        workers.register(id);
        Job current = null;
        log.info("Worker {} started", id);
        while (!Thread.currentThread().isInterrupted()) {
            try {
                jobs.maintain();
                String status = workers.status(id);
                if (status.equals("killed")) {
                    // Abandon this incarnation permanently. Its supervisor can only
                    // register a new ID on an explicit restart after expiry.
                    current = null;
                    String nextId = UUID.randomUUID().toString();
                    if (workers.restartIfRequested(id, nextId)) {
                        id = nextId;
                        log.info("Worker {} restarted as new incarnation", id);
                    }
                } else if (status.equals("online")) {
                    if (current == null) {
                        current = workers.claim(id).orElse(null);
                    } else if (!workers.advance(id, current)) {
                        current = null;
                    }
                }
            } catch (RuntimeException exception) {
                log.error("Worker {} operation failed", id, exception);
            }
            pause();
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
