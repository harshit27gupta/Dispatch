package com.dispatch;

import com.dispatch.jobs.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class JobFinishIT extends PostgresITSupport {
    @ParameterizedTest
    @ValueSource(longs = {4, 6})
    void wrongLeaseIsRejectedAndLogged(long wrongLease) {
        Job running = runningFixture();
        JobDetail before = store.find(running.id()).orElseThrow();
        assertThat(store.finish(running.id(), wrongLease, JobResult.success()))
                .isEqualTo(FinishOutcome.REJECTED);
        JobDetail after = store.find(running.id()).orElseThrow();
        assertThat(after.job()).isEqualTo(before.job());
        assertThat(after.attempts()).isEqualTo(before.attempts());
        assertThat(after.events()).hasSize(before.events().size() + 1);
        assertThat(after.events().getLast().type()).isEqualTo("result_rejected");
    }

    @Test
    void onlyFirstFinishIsAccepted() {
        Job running = runningFixture();
        assertThat(store.finish(running.id(), running.leaseNumber(), JobResult.success()))
                .isEqualTo(FinishOutcome.ACCEPTED);
        JobDetail finished = store.find(running.id()).orElseThrow();
        assertThat(finished.job().state()).isEqualTo(JobState.succeeded);
        assertThat(finished.job().workerId()).isNull();
        assertThat(finished.job().finishedAt()).isNotNull();
        assertThat(finished.attempts()).singleElement().satisfies(attempt -> {
            assertThat(attempt.state()).isEqualTo("succeeded");
            assertThat(attempt.finishedAt()).isNotNull();
        });
        assertThat(finished.events().getLast().type()).isEqualTo("succeeded");
        assertThat(store.finish(running.id(), running.leaseNumber(), JobResult.failure("duplicate")))
                .isEqualTo(FinishOutcome.REJECTED);
        JobDetail afterDuplicate = store.find(running.id()).orElseThrow();
        assertThat(afterDuplicate.job()).isEqualTo(finished.job());
        assertThat(afterDuplicate.attempts()).isEqualTo(finished.attempts());
        assertThat(afterDuplicate.events()).hasSize(finished.events().size() + 1);
        assertThat(afterDuplicate.events().getLast().type()).isEqualTo("result_rejected");
    }

    @Test
    void failedResultMarksJobDeadAndRecordsError() {
        Job running = runningFixture();
        assertThat(store.finish(running.id(), running.leaseNumber(), JobResult.failure("handler error")))
                .isEqualTo(FinishOutcome.ACCEPTED);
        JobDetail detail = store.find(running.id()).orElseThrow();
        assertThat(detail.job().state()).isEqualTo(JobState.dead);
        assertThat(detail.job().workerId()).isNull();
        assertThat(detail.job().finishedAt()).isNotNull();
        assertThat(detail.attempts()).singleElement().satisfies(attempt -> {
            assertThat(attempt.state()).isEqualTo("failed");
            assertThat(attempt.error()).isEqualTo("handler error");
            assertThat(attempt.finishedAt()).isNotNull();
        });
        assertThat(detail.events().getLast().type()).isEqualTo("dead");
    }

    @Test
    void unknownJobReturnsNotFound() {
        assertThat(store.finish(999999, 1, JobResult.success())).isEqualTo(FinishOutcome.NOT_FOUND);
        assertThat(count("SELECT count(*) FROM events")).isZero();
    }
}
