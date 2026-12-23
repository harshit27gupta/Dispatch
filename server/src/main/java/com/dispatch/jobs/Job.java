package com.dispatch.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record Job(
        long id, String name, String queue, JsonNode payload, int priority,
        JobState state, Instant dueAt, long leaseNumber, Instant leaseExpiresAt,
        String workerId, String idempotencyKey, Instant createdAt, Instant finishedAt,
        Instant plannedAt, int failureCount, int crashCount, int maxFailures, int maxCrashes,
        Long scheduleId, Long replayOf, Long replayRoot
) {}
