package com.dispatch.api;

import com.dispatch.jobs.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.Map;

@RestController
@Profile("api")
@RequestMapping("/jobs")
public class JobController {
    private final JobService service;
    private final JobStore store;

    public JobController(JobService service, JobStore store) {
        this.service = service;
        this.store = store;
    }

    @PostMapping
    public ResponseEntity<Job> submit(@Valid @RequestBody SubmitJob request) {
        Submission submission = service.submit(request);
        Job job = submission.job();
        return submission.created()
                ? ResponseEntity.created(URI.create("/jobs/" + job.id())).body(job)
                : ResponseEntity.ok(job);
    }

    @GetMapping("/{id}")
    public ResponseEntity<JobDetail> find(@PathVariable long id) {
        return service.find(id).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<Job> cancel(@PathVariable long id) {
        return service.cancel(id).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping
    public JobPage list(@RequestParam(required = false) JobState state,
                        @RequestParam(defaultValue = "0") @Min(0) int page,
                        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return service.list(state, page, size);
    }

    @PostMapping("/{id}/replay")
    public ResponseEntity<Job> replay(@PathVariable long id) {
        return store.replay(id).map(job -> ResponseEntity.created(URI.create("/jobs/" + job.id())).body(job))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @ExceptionHandler(ReplayConflictException.class)
    public ResponseEntity<Map<String, Object>> replayConflict(ReplayConflictException exception) {
        var response = new java.util.HashMap<String, Object>();
        response.put("error", exception.getMessage());
        if (exception.activeJobId() != null) response.put("activeJobId", exception.activeJobId());
        return ResponseEntity.status(409).body(response);
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<Map<String, String>> conflict(IdempotencyConflictException exception) {
        return ResponseEntity.status(409).body(Map.of("error", exception.getMessage()));
    }
}
