package com.dispatch.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record JobEvent(long id, long jobId, String type, JsonNode details, Instant createdAt) {}
