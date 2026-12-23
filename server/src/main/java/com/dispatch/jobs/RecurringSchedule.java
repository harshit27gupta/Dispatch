package com.dispatch.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record RecurringSchedule(
        long id, String name, String queue, JsonNode payload, int priority,
        int intervalSeconds, int runs, int generated, Instant nextPlannedAt,
        int maxFailures, int maxCrashes, Instant createdAt
) {}
