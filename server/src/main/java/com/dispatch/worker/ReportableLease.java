package com.dispatch.worker;

public record ReportableLease(long jobId, long leaseNumber, String workerId) {}
