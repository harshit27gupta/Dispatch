package com.dispatch.jobs;

public enum JobState {
    scheduled, queued, running, retrying, cancelling, succeeded, dead, cancelled
}
