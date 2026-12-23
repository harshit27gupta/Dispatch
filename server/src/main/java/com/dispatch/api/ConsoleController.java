package com.dispatch.api;

import com.dispatch.jobs.*;
import com.dispatch.worker.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.List;

@RestController
@Profile("api")
public class ConsoleController {
    private final JdbcClient jdbc;
    private final JobStore jobs;
    private final WorkerRegistry workers;

    public ConsoleController(JdbcClient jdbc, JobStore jobs, WorkerRegistry workers) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.workers = workers;
    }

    public record Snapshot(Instant now, JobPage jobs, List<RecurringSchedule> schedules,
                           List<WorkerInfo> workers) {}

    @GetMapping("/console")
    public Snapshot snapshot() {
        Instant now = jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single().toInstant();
        return new Snapshot(now, jobs.recentJobs(), jobs.listSchedules(), workers.list());
    }
}
