package com.dispatch.jobs;

import java.util.List;

public record JobDetail(Job job, List<Attempt> attempts, List<JobEvent> events) {}
