package com.dispatch;

import com.dispatch.jobs.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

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
        JobEvent rejection = after.events().getLast();
        assertThat(rejection.type()).isEqualTo("result_rejected");
        assertThat(rejection.details().path("submittedLease").isIntegralNumber()).isTrue();
        assertThat(rejection.details().path("submittedLease").longValue()).isEqualTo(wrongLease);
        assertThat(rejection.details().path("currentLease").isIntegralNumber()).isTrue();
        assertThat(rejection.details().path("currentLease").longValue()).isEqualTo(running.leaseNumber());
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

    private record Completion(JobResult result, FinishOutcome outcome) {}

    @RepeatedTest(10)
    @Timeout(60)
    void twentySimultaneousFinishesAcceptOnlyOneResult() throws Exception {
        Job running = runningFixture();
        ExecutorService workers = Executors.newFixedThreadPool(20);
        CompletionService<Completion> completions = new ExecutorCompletionService<>(workers);
        CyclicBarrier start = new CyclicBarrier(20);
        List<Completion> completed = new ArrayList<>();
        boolean terminated;
        try {
            for (int i = 0; i < 20; i++) {
                JobResult result = i % 2 == 0
                        ? JobResult.success()
                        : JobResult.failure("concurrent failure " + i);
                completions.submit(() -> {
                    start.await(15, TimeUnit.SECONDS);
                    FinishOutcome outcome = store.finish(running.id(), running.leaseNumber(), result);
                    return new Completion(result, outcome);
                });
            }
            for (int i = 0; i < 20; i++) {
                completed.add(completions.take().get());
            }
        } finally {
            terminated = stopWorkers(workers);
        }
        assertThat(terminated).isTrue();
        assertThat(completed).filteredOn(c -> c.outcome() == FinishOutcome.ACCEPTED).hasSize(1);
        assertThat(completed).filteredOn(c -> c.outcome() == FinishOutcome.REJECTED).hasSize(19);

        JobResult accepted = completed.stream()
                .filter(c -> c.outcome() == FinishOutcome.ACCEPTED)
                .findFirst().orElseThrow().result();
        JobDetail detail = store.find(running.id()).orElseThrow();
        JobState expectedState = accepted.succeeded() ? JobState.succeeded : JobState.dead;
        assertThat(detail.job().state()).isEqualTo(expectedState);
        assertThat(detail.job().leaseNumber()).isEqualTo(running.leaseNumber());
        assertThat(detail.job().workerId()).isNull();
        assertThat(detail.job().finishedAt()).isNotNull();
        assertThat(detail.attempts()).singleElement().satisfies(attempt -> {
            assertThat(attempt.leaseNumber()).isEqualTo(running.leaseNumber());
            assertThat(attempt.workerId()).isEqualTo(running.workerId());
            assertThat(attempt.state()).isEqualTo(accepted.succeeded() ? "succeeded" : "failed");
            assertThat(attempt.error()).isEqualTo(accepted.error());
            assertThat(attempt.finishedAt()).isNotNull();
        });
        assertThat(detail.events()).filteredOn(e -> e.type().equals("succeeded") || e.type().equals("dead"))
                .singleElement().satisfies(event -> assertThat(event.type()).isEqualTo(expectedState.name()));
        assertThat(detail.events()).filteredOn(e -> e.type().equals("result_rejected")).hasSize(19);
    }
}
