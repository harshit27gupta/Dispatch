package com.dispatch.jobs;

import java.util.List;

public record JobPage(List<Job> jobs, int page, int size, long total) {}
