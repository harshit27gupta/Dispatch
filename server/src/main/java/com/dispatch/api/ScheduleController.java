package com.dispatch.api;

import com.dispatch.jobs.CreateSchedule;
import com.dispatch.jobs.RecurringSchedule;
import com.dispatch.jobs.JobStore;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@Profile("api")
@RequestMapping("/schedules")
public class ScheduleController {
    private final JobStore store;

    public ScheduleController(JobStore store) {
        this.store = store;
    }

    @GetMapping
    public List<RecurringSchedule> list() {
        return store.listSchedules();
    }

    @PostMapping
    public ResponseEntity<RecurringSchedule> create(@Valid @RequestBody CreateSchedule request) {
        RecurringSchedule schedule = store.createSchedule(request);
        return ResponseEntity.status(201).body(schedule);
    }
}
