package com.dispatch.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;

public record SubmitJob(
        @NotBlank String name,
        @NotBlank String queue,
        @NotNull JsonNode payload,
        @Min(1) @Max(3) Integer priority,
        Instant dueAt,
        @Pattern(regexp = "(?s).*\\S.*") String idempotencyKey
) {
    public int effectivePriority() {
        return priority == null ? 2 : priority;
    }
}
