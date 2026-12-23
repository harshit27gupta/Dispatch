package com.dispatch.api;

import com.dispatch.jobs.FinishOutcome;
import com.dispatch.worker.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@Profile("api")
public class WorkerController {
    private final WorkerRegistry workers;

    public WorkerController(WorkerRegistry workers) {
        this.workers = workers;
    }

    @GetMapping("/workers")
    public List<WorkerInfo> list() {
        return workers.list();
    }

    @PostMapping("/workers/{id}/{action}")
    public ResponseEntity<Void> control(@PathVariable String id, @PathVariable String action) {
        return workers.control(id, action) ? ResponseEntity.accepted().build()
                : ResponseEntity.status(409).build();
    }

    public record ResultRequest(long leaseNumber, boolean succeeded) {}

    @PostMapping("/jobs/{id}/demo-result")
    public ResponseEntity<Void> result(@PathVariable long id, @RequestBody ResultRequest request) {
        return workers.requestResult(id, request.leaseNumber(), request.succeeded())
                ? ResponseEntity.accepted().build() : ResponseEntity.status(409).build();
    }

    @GetMapping("/jobs/{id}/reportable-leases")
    public List<ReportableLease> reportable(@PathVariable long id) {
        return workers.reportable(id);
    }

    @PostMapping("/jobs/{id}/late-result/{lease}")
    public ResponseEntity<Map<String, FinishOutcome>> late(@PathVariable long id, @PathVariable long lease) {
        return workers.sendLate(id, lease).map(outcome -> ResponseEntity.ok(Map.of("outcome", outcome)))
                .orElseGet(() -> ResponseEntity.status(409).build());
    }
}
