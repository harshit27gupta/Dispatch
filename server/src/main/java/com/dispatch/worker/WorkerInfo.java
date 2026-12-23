package com.dispatch.worker;

import java.time.Instant;

public record WorkerInfo(String id, String status, String mode, Instant startedAt, Instant lastHeartbeat,
                         Long jobId, Instant leaseExpiresAt, boolean restartable, String restartedAs) {}
