package com.dispatch;

import com.dispatch.jobs.FinishOutcome;
import com.dispatch.jobs.JobResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrentWorkersIT extends PostgresITSupport {
    @Test
    @Timeout(180)
    void fiftyWorkersProcessTenThousandJobsWithoutDuplicateLeases() throws Exception {
        sql.update("""
                INSERT INTO jobs (name, queue, payload)
                SELECT 'job-' || n, 'default', '{}'::jsonb
                FROM generate_series(1, 10000) AS n
                """);
        sql.update("INSERT INTO events (job_id, type) SELECT id, 'created' FROM jobs");

        ExecutorService workers = Executors.newFixedThreadPool(50);
        CompletionService<Integer> results = new ExecutorCompletionService<>(workers);
        CyclicBarrier start = new CyclicBarrier(50);
        boolean terminated;
        try {
            for (int i = 0; i < 50; i++) {
                String workerId = "worker-" + i;
                results.submit(() -> {
                    start.await(20, TimeUnit.SECONDS);
                    int completed = 0;
                    while (!Thread.currentThread().isInterrupted()) {
                        var claimed = store.claim(workerId);
                        if (claimed.isEmpty()) {
                            return completed;
                        }
                        var job = claimed.get();
                        assertThat(job.workerId()).isEqualTo(workerId);
                        assertThat(job.leaseNumber()).isEqualTo(1);
                        assertThat(store.finish(job.id(), job.leaseNumber(), JobResult.success()))
                                .isEqualTo(FinishOutcome.ACCEPTED);
                        completed++;
                    }
                    return completed;
                });
            }
            int finished = 0;
            for (int i = 0; i < 50; i++) {
                // A worker failure propagates from Future.get; never retry or suppress it.
                int workerCompleted = results.take().get();
                assertThat(workerCompleted).as("every worker completes at least one job").isPositive();
                finished += workerCompleted;
            }

            assertThat(finished).isEqualTo(10000);
            assertThat(count("SELECT count(*) FROM jobs WHERE state='succeeded' AND lease_number=1"))
                    .isEqualTo(10000);
            assertThat(count("SELECT count(*) FROM attempts")).isEqualTo(10000);
            assertThat(count("""
                    SELECT count(*) FROM jobs j
                    WHERE (SELECT count(*) FROM attempts a
                           WHERE a.job_id=j.id AND a.lease_number=j.lease_number
                             AND a.state='succeeded') <> 1
                    """)).isZero();
            assertThat(count("SELECT count(*) FROM attempts WHERE state='running'")).isZero();
        } finally {
            terminated = stopWorkers(workers);
        }
        assertThat(terminated).as("worker threads terminated").isTrue();
    }
}
