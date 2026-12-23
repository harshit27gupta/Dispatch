package com.dispatch.jobs;

public record JobResult(boolean succeeded, String error) {
    public static JobResult success() {
        return new JobResult(true, null);
    }

    public static JobResult failure(String error) {
        return new JobResult(false, error);
    }
}
