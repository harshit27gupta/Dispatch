package com.dispatch;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobDetail;
import com.dispatch.jobs.JobState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JobClaimIT extends PostgresITSupport {
    @Test
    void claimsByPriorityThenDueTimeThenIdAndIgnoresFutureJobs() {
        Job low = submit("low", 1);
        Job lateHigh = submit("high-later", 3);
        Job earlyHigh1 = submit("high-earlier-1", 3);
        Job earlyHigh2 = submit("high-earlier-2", 3);
        Job medium = submit("medium", 2);
        Job future = submit("future", 3);
        sql.update("UPDATE jobs SET due_at=CURRENT_TIMESTAMP - interval '1 minute' WHERE id=?", lateHigh.id());
        sql.update("UPDATE jobs SET due_at=CURRENT_TIMESTAMP - interval '2 minutes' WHERE id IN (?, ?)",
                earlyHigh1.id(), earlyHigh2.id());
        sql.update("UPDATE jobs SET due_at=CURRENT_TIMESTAMP + interval '1 day' WHERE id=?", future.id());

        List<Long> actual = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Job claimed = store.claim("worker-" + i).orElseThrow();
            actual.add(claimed.id());
            assertThat(claimed.state()).isEqualTo(JobState.running);
            assertThat(claimed.leaseNumber()).isEqualTo(1);
            assertThat(claimed.workerId()).isEqualTo("worker-" + i);
            assertThat(count("SELECT count(*) FROM attempts WHERE job_id=? AND state='running'",
                    claimed.id())).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM events WHERE job_id=? AND type='claimed'",
                    claimed.id())).isEqualTo(1);
        }

        assertThat(actual).containsExactly(earlyHigh1.id(), earlyHigh2.id(),
                lateHigh.id(), medium.id(), low.id());
        assertThat(store.claim("empty")).isEmpty();
        assertThat(store.find(future.id()).orElseThrow().job().state()).isEqualTo(JobState.queued);
    }

    @Test
    @Timeout(30)
    void lockedHighestPriorityJobIsSkippedThenClaimedAfterRelease() throws Exception {
        Job highest = submit("highest", 3);
        Job next = submit("next", 2);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        boolean terminated;
        try (Connection lockConnection = sql.getDataSource().getConnection()) {
            lockConnection.setAutoCommit(false);
            try (PreparedStatement statement = lockConnection.prepareStatement(
                    "SELECT id FROM jobs WHERE id = ? FOR UPDATE")) {
                statement.setLong(1, highest.id());
                try (ResultSet rows = statement.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong("id")).isEqualTo(highest.id());
                }

                Future<Job> claimed = worker.submit(() -> store.claim("skip-worker").orElseThrow());
                assertThat(claimed.get(5, TimeUnit.SECONDS).id()).isEqualTo(next.id());
                assertThat(store.find(highest.id()).orElseThrow().job().state())
                        .isEqualTo(JobState.queued);
            } finally {
                lockConnection.rollback();
            }
        } finally {
            terminated = stopWorkers(worker);
        }
        assertThat(terminated).isTrue();
        assertThat(store.claim("first-worker").orElseThrow().id()).isEqualTo(highest.id());
    }

    @Test
    void claimIncreasesExistingLeaseNumber() {
        Job queued = submit("previous-lease", 2);
        sql.update("UPDATE jobs SET lease_number = 5 WHERE id = ?", queued.id());

        Job claimed = store.claim("next-worker").orElseThrow();
        assertThat(claimed.id()).isEqualTo(queued.id());
        assertThat(claimed.leaseNumber()).isEqualTo(6);
        JobDetail detail = store.find(queued.id()).orElseThrow();
        assertThat(detail.job().leaseNumber()).isEqualTo(6);
        assertThat(detail.attempts()).singleElement().satisfies(attempt -> {
            assertThat(attempt.leaseNumber()).isEqualTo(6);
            assertThat(attempt.workerId()).isEqualTo("next-worker");
            assertThat(attempt.state()).isEqualTo("running");
        });
    }
}
