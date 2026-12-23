package com.dispatch.jobs;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;

public record CreateSchedule(
        @NotBlank String name,
        @NotBlank String queue,
        @NotNull JsonNode payload,
        @Min(1) @Max(3) int priority,
        @Min(1) @Max(86400) int intervalSeconds,
        @Min(1) @Max(100) int runs,
        @Min(1) @Max(100) int maxFailures,
        @Min(1) @Max(100) int maxCrashes
) {
    @AssertTrue(message = "name, queue and payload must be valid PostgreSQL text")
    @JsonIgnore
    public boolean isValidPayload() {
        SubmitJob job = new SubmitJob(name, queue, payload, priority, null, null, maxFailures, maxCrashes);
        return job.isPayloadPresent() && job.isPostgresTextSafe();
    }
}
