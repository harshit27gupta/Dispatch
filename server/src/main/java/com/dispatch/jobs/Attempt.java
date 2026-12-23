package com.dispatch.jobs;

import java.time.Instant;

public record Attempt(
        long id, long jobId, long leaseNumber, String workerId, String state,
        Instant startedAt, Instant finishedAt, String error
) {}
