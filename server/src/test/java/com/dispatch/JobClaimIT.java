package com.dispatch;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobState;
import org.junit.jupiter.api.Test;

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
}
