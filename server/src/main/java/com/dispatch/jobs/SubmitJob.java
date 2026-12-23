package com.dispatch.jobs;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public record SubmitJob(
        @NotBlank String name,
        @NotBlank String queue,
        @NotNull JsonNode payload,
        @Min(1) @Max(3) Integer priority,
        Instant dueAt,
        @Pattern(regexp = "(?s).*\\S.*") @Size(max = 200) String idempotencyKey,
        @Min(1) @Max(100) Integer maxFailures,
        @Min(1) @Max(100) Integer maxCrashes
) {
    public SubmitJob(String name, String queue, JsonNode payload, Integer priority,
                     Instant dueAt, String idempotencyKey) {
        this(name, queue, payload, priority, dueAt, idempotencyKey, null, null);
    }

    public int effectiveMaxFailures() {
        return maxFailures == null ? 1 : maxFailures;
    }

    public int effectiveMaxCrashes() {
        return maxCrashes == null ? 1 : maxCrashes;
    }

    @AssertTrue(message = "payload must not be null")
    @JsonIgnore
    public boolean isPayloadPresent() {
        return payload != null && !payload.isNull();
    }

    @AssertTrue(message = "name, queue, idempotencyKey and payload must not contain U+0000")
    @JsonIgnore
    public boolean isPostgresTextSafe() {
        return !containsNul(name) && !containsNul(queue)
                && !containsNul(idempotencyKey) && !containsNul(payload);
    }

    private static boolean containsNul(String value) {
        return value != null && value.indexOf(0) >= 0;
    }

    private static boolean containsNul(JsonNode node) {
        if (node == null) {
            return false;
        }
        if (node.isTextual()) {
            return containsNul(node.textValue());
        }
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (containsNul(field.getKey()) || containsNul(field.getValue())) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                if (containsNul(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    public int effectivePriority() {
        return priority == null ? 2 : priority;
    }
}
