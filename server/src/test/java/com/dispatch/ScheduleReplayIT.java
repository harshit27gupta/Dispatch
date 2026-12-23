package com.dispatch;

import com.dispatch.jobs.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScheduleReplayIT extends PostgresITSupport {
    @Test
    @Timeout(30)
    void concurrentSchedulersGenerateExactlyOneJobPerPlannedTime() throws Exception {
        RecurringSchedule schedule = store.createSchedule(new CreateSchedule(
                "every-ten-seconds", "default", json.createObjectNode(), 2, 10, 4, 2, 2));
        sql.update("UPDATE schedules SET next_planned_at=clock_timestamp()-interval '40 seconds' WHERE id=?", schedule.id());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CyclicBarrier barrier = new CyclicBarrier(8);
        try {
            var tasks = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return store.maintain();
                }));
            }
            int count = 0;
            for (var task : tasks) count += task.get(10, TimeUnit.SECONDS);
            assertThat(count).isEqualTo(4);
        } finally {
            stopWorkers(pool);
        }
        assertThat(store.maintain()).isZero();
        assertThat(count("SELECT count(*) FROM jobs WHERE schedule_id=?", schedule.id())).isEqualTo(4);
        assertThat(count("SELECT count(DISTINCT planned_at) FROM jobs WHERE schedule_id=?", schedule.id()))
                .isEqualTo(4);
        assertThat(store.listSchedules().getFirst().generated()).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM events WHERE type='created'")).isEqualTo(4);
    }

    @Test
    @Timeout(30)
    void concurrentReplayRequestsBlockAllButOneAndPreserveHistory() throws Exception {
        Job original = submit("original", 3);
        Job claimed = store.claim("worker").orElseThrow();
        store.finish(claimed.id(), claimed.leaseNumber(), JobResult.failure("dead"));
        JobDetail before = store.find(original.id()).orElseThrow();
        ExecutorService pool = Executors.newFixedThreadPool(12);
        CyclicBarrier barrier = new CyclicBarrier(12);
        try {
            var tasks = new ArrayList<Future<Long>>();
            for (int i = 0; i < 12; i++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        return store.replay(original.id()).orElseThrow().id();
                    } catch (ReplayConflictException exception) {
                        assertThat(exception.activeJobId()).isNotNull();
                        return -exception.activeJobId();
                    }
                }));
            }
            var results = new ArrayList<Long>();
            for (var task : tasks) results.add(task.get(10, TimeUnit.SECONDS));
            assertThat(results).filteredOn(id -> id > 0).hasSize(1);
            long replayId = results.stream().filter(id -> id > 0).findFirst().orElseThrow();
            assertThat(results).filteredOn(id -> id < 0).hasSize(11).allMatch(id -> id == -replayId);
            assertThat(store.find(original.id()).orElseThrow().attempts()).isEqualTo(before.attempts());
            Job replay = store.find(replayId).orElseThrow().job();
            assertThat(replay.leaseNumber()).isZero();
            assertThat(replay.failureCount()).isZero();
            assertThat(replay.replayOf()).isEqualTo(original.id());
            assertThat(replay.replayRoot()).isEqualTo(original.id());
            store.cancel(replayId);
            assertThat(store.replay(original.id()).orElseThrow().id()).isNotEqualTo(replayId);
        } finally {
            stopWorkers(pool);
        }
    }

    @Test
    void nonDeadJobCannotBeReplayed() {
        Job job = submit("queued", 2);
        assertThrows(ReplayConflictException.class, () -> store.replay(job.id()));
    }
}
