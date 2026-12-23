package com.dispatch.jobs;

public class IdempotencyConflictException extends RuntimeException {
    public IdempotencyConflictException() {
        super("Idempotency key is already associated with a different request");
    }
}
