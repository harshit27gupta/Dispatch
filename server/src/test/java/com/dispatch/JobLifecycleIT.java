package com.dispatch;

import com.dispatch.jobs.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.OffsetDateTime;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

class JobLifecycleIT extends PostgresITSupport {
    private Job submitWithBudgets(int failures, int crashes) {
        return store.submit(new SubmitJob("demo", "default", json.createObjectNode(),
                2, null, null, failures, crashes)).job();
    }

    private Job get(long id) {
        return store.find(id).orElseThrow().job();
    }

    private void expire(long id) {
        sql.update("UPDATE jobs SET lease_expires_at = clock_timestamp() - interval '1 second' WHERE id=?", id);
    }

    @Test
    void heartbeatExtendsOnlyCurrentUnexpiredLease() {
        submitWithBudgets(2, 2);
        Job first = store.claim("alpha").orElseThrow();
        sql.update("UPDATE jobs SET lease_expires_at=clock_timestamp()+interval '1 second' WHERE id=?", first.id());
        var old = get(first.id()).leaseExpiresAt();
        assertThat(store.heartbeat(first.id(), first.leaseNumber(), "other")).isFalse();
        assertThat(get(first.id()).leaseExpiresAt()).isEqualTo(old);
        assertThat(store.heartbeat(first.id(), first.leaseNumber(), "alpha")).isTrue();
        assertThat(get(first.id()).leaseExpiresAt()).isAfter(old);
        expire(first.id());
        assertThat(store.heartbeat(first.id(), first.leaseNumber(), "alpha")).isFalse();
    }

    @Test
    void expiredLeaseIsReclaimedAndOldResultIsRejectedAtEveryStage() {
        submitWithBudgets(2, 2);
        Job original = store.claim("alpha").orElseThrow();
        assertThat(store.maintain()).isZero();
        assertThat(get(original.id()).state()).isEqualTo(JobState.running);
        expire(original.id());
        assertThat(store.finish(original.id(), original.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.REJECTED);
        assertThat(get(original.id()).state()).isEqualTo(JobState.running);
        assertThat(store.maintain()).isEqualTo(1);
        assertThat(get(original.id()).state()).isEqualTo(JobState.queued);
        assertThat(get(original.id()).crashCount()).isEqualTo(1);
        assertThat(get(original.id()).failureCount()).isZero();
        Job next = store.claim("beta").orElseThrow();
        assertThat(next.leaseNumber()).isEqualTo(original.leaseNumber() + 1);
        assertThat(store.finish(original.id(), original.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.REJECTED);
        assertThat(store.finish(next.id(), next.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.ACCEPTED);
        assertThat(store.finish(original.id(), original.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.REJECTED);
        JobDetail detail = store.find(original.id()).orElseThrow();
        assertThat(detail.job().state()).isEqualTo(JobState.succeeded);
        assertThat(detail.attempts()).extracting(Attempt::state).containsExactly("expired", "succeeded");
        assertThat(detail.events()).filteredOn(e -> e.type().equals("result_rejected")).hasSize(3);
    }

    @Test
    void retryDelayAndIndependentFailureCrashCaps() {
        submitWithBudgets(2, 2);
        Job first = store.claim("a").orElseThrow();
        assertThat(store.finish(first.id(), first.leaseNumber(), JobResult.failure("retry me")))
                .isEqualTo(FinishOutcome.ACCEPTED);
        assertThat(get(first.id()).state()).isEqualTo(JobState.retrying);
        assertThat(get(first.id()).failureCount()).isEqualTo(1);
        assertThat(store.claim("b")).isEmpty();
        sql.update("UPDATE jobs SET due_at=clock_timestamp()-interval '1 second' WHERE id=?", first.id());
        assertThat(store.maintain()).isEqualTo(1);
        Job second = store.claim("b").orElseThrow();
        expire(second.id());
        assertThat(store.maintain()).isEqualTo(1);
        Job third = store.claim("c").orElseThrow();
        assertThat(third.failureCount()).isEqualTo(1);
        assertThat(third.crashCount()).isEqualTo(1);
        assertThat(store.finish(third.id(), third.leaseNumber(), JobResult.failure("exhausted")))
                .isEqualTo(FinishOutcome.ACCEPTED);
        Job dead = get(first.id());
        assertThat(dead.state()).isEqualTo(JobState.dead);
        assertThat(dead.failureCount()).isEqualTo(2);
        assertThat(dead.crashCount()).isEqualTo(1);
    }

    @Test
    @Timeout(30)
    void simultaneousReapersConsumeOneCrash() throws Exception {
        submitWithBudgets(3, 1);
        Job job = store.claim("lost").orElseThrow();
        expire(job.id());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CyclicBarrier barrier = new CyclicBarrier(8);
        try {
            var tasks = new java.util.ArrayList<Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return store.maintain();
                }));
            }
            int changed = 0;
            for (var task : tasks) changed += task.get(10, TimeUnit.SECONDS);
            assertThat(changed).isEqualTo(1);
        } finally {
            stopWorkers(pool);
        }
        JobDetail detail = store.find(job.id()).orElseThrow();
        assertThat(detail.job().state()).isEqualTo(JobState.dead);
        assertThat(detail.job().crashCount()).isEqualTo(1);
        assertThat(detail.job().failureCount()).isZero();
        assertThat(detail.events()).filteredOn(e -> e.type().equals("lease_expired")).hasSize(1);
    }

    @Test
    void cancellationRetainsLeaseUntilValidWorkerAcknowledges() {
        submitWithBudgets(2, 2);
        Job job = store.claim("worker").orElseThrow();
        Job cancelling = store.cancel(job.id()).orElseThrow();
        assertThat(cancelling.state()).isEqualTo(JobState.cancelling);
        assertThat(cancelling.workerId()).isEqualTo("worker");
        assertThat(cancelling.leaseExpiresAt()).isEqualTo(job.leaseExpiresAt());
        assertThat(store.finish(job.id(), job.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.REJECTED);
        assertThat(store.confirmCancellation(job.id(), job.leaseNumber() + 1, "worker")).isFalse();
        assertThat(store.confirmCancellation(job.id(), job.leaseNumber(), "stranger")).isFalse();
        assertThat(store.confirmCancellation(job.id(), job.leaseNumber(), "worker")).isTrue();
        assertThat(get(job.id()).state()).isEqualTo(JobState.cancelled);
        assertThat(get(job.id()).workerId()).isNull();
        assertThat(store.finish(job.id(), job.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.REJECTED);
    }

    @Test
    void cancellationExpiryDoesNotRequeue() {
        submitWithBudgets(3, 3);
        Job job = store.claim("worker").orElseThrow();
        store.cancel(job.id());
        expire(job.id());
        assertThat(store.maintain()).isEqualTo(1);
        assertThat(get(job.id()).state()).isEqualTo(JobState.cancelled);
        assertThat(store.claim("replacement")).isEmpty();
    }

    @Test
    void futureSubmissionIsScheduledUntilDueAndCanBeCancelledWithoutAttempt() {
        var future = sql.queryForObject("SELECT clock_timestamp()+interval '1 hour'", OffsetDateTime.class);
        Job job = store.submit(new SubmitJob("future", "default", json.createObjectNode(),
                3, future.toInstant(), null)).job();
        assertThat(job.state()).isEqualTo(JobState.scheduled);
        assertThat(store.claim("worker")).isEmpty();
        assertThat(store.maintain()).isZero();
        sql.update("UPDATE jobs SET due_at=clock_timestamp()-interval '1 second' WHERE id=?", job.id());
        assertThat(store.maintain()).isEqualTo(1);
        assertThat(get(job.id()).state()).isEqualTo(JobState.queued);
        assertThat(store.cancel(job.id()).orElseThrow().state()).isEqualTo(JobState.cancelled);
        assertThat(store.find(job.id()).orElseThrow().attempts()).isEmpty();
    }
}
