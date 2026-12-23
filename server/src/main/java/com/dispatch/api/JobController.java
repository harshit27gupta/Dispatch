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

    public JobController(JobService service) {
        this.service = service;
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

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<Map<String, String>> conflict(IdempotencyConflictException exception) {
        return ResponseEntity.status(409).body(Map.of("error", exception.getMessage()));
    }
}
