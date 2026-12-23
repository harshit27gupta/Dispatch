package com.dispatch.jobs;

public class ReplayConflictException extends RuntimeException {
    private final Long activeJobId;

    public ReplayConflictException(String message, Long activeJobId) {
        super(message);
        this.activeJobId = activeJobId;
    }

    public Long activeJobId() {
        return activeJobId;
    }
}
