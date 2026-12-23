package com.dispatch.worker;

import com.dispatch.jobs.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class WorkerRegistry {
    private final JdbcClient jdbc;
    private final JobStore jobs;

    public WorkerRegistry(JdbcClient jdbc, JobStore jobs) {
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    private record Control(String status, boolean restartRequested, String restartedAs,
                           Long commandJob, Long commandLease, String commandResult) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void register(String id) {
        jdbc.sql("INSERT INTO workers (id) VALUES (:id)").param("id", id).update();
    }

    public String status(String id) {
        return jdbc.sql("SELECT status FROM workers WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    private Optional<Control> lock(String id) {
        return jdbc.sql("SELECT * FROM workers WHERE id = :id FOR UPDATE")
                .param("id", id).query((r, i) -> new Control(r.getString("status"),
                        r.getBoolean("restart_requested"), r.getString("restarted_as"),
                        r.getObject("command_job_id", Long.class), r.getObject("command_lease", Long.class),
                        r.getString("command_result"))).optional();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Job> claim(String id) {
        Optional<Control> control = lock(id);
        if (control.isEmpty() || !control.get().status().equals("online")) return Optional.empty();
        touch(id);
        // One registered worker owns at most one attempt.
        if (busy(id)) return Optional.empty();
        return jobs.claim(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean control(String id, String action) {
        Optional<Control> locked = lock(id);
        if (locked.isEmpty()) return false;
        Control worker = locked.get();
        switch (action) {
            case "pause" -> {
                if (!worker.status().equals("online")) return false;
                setStatus(id, "paused");
                jdbc.sql("""
                        INSERT INTO reportable_leases (job_id, lease_number, worker_id)
                        SELECT id, lease_number, worker_id FROM jobs
                        WHERE worker_id = :id AND state IN ('running','cancelling')
                        ON CONFLICT DO NOTHING
                        """).param("id", id).update();
                workerEvent(id, "worker_paused");
            }
            case "kill" -> {
                if (worker.status().equals("killed")) return false;
                setStatus(id, "killed");
                jdbc.sql("DELETE FROM reportable_leases WHERE worker_id = :id").param("id", id).update();
                clearCommand(id);
                workerEvent(id, "worker_killed");
            }
            case "resume" -> {
                if (!worker.status().equals("paused")) return false;
                setStatus(id, "online");
                touch(id);
                workerEvent(id, "worker_resumed");
            }
            case "restart" -> {
                if (!worker.status().equals("killed") || worker.restartRequested()
                        || worker.restartedAs() != null || busy(id)) return false;
                int updated = jdbc.sql("""
                        UPDATE workers SET restart_requested = TRUE
                        WHERE id = :id AND last_heartbeat <= clock_timestamp() - interval '8 seconds'
                        """).param("id", id).update();
                if (updated != 1) return false;
            }
            default -> { return false; }
        }
        return true;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean restartIfRequested(String oldId, String newId) {
        Optional<Control> locked = lock(oldId);
        if (locked.isEmpty() || !locked.get().restartRequested()
                || locked.get().restartedAs() != null || busy(oldId)) return false;
        register(newId);
        jdbc.sql("UPDATE workers SET restart_requested=FALSE, restarted_as=:newId WHERE id=:oldId")
                .param("newId", newId).param("oldId", oldId).update();
        return true;
    }

    /**
     * Tick the real worker process. Returns true while it still owns an active
     * demo attempt; false when it may poll for its next job. A paused worker
     * deliberately stops heartbeats and retains the attempt token.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean advance(String workerId, Job claimed) {
        Optional<Control> locked = lock(workerId);
        if (locked.isEmpty() || locked.get().status().equals("killed")) return false;
        Control c = locked.get();
        if (c.status().equals("paused")) return true;
        touch(workerId);
        if (!jobs.heartbeat(claimed.id(), claimed.leaseNumber(), workerId)) {
            clearCommand(workerId);
            return false;
        }
        Job actual = jobs.find(claimed.id()).orElseThrow().job();
        if (actual.state() == JobState.cancelling) {
            jobs.confirmCancellation(claimed.id(), claimed.leaseNumber(), workerId);
            clearCommand(workerId);
            return false;
        }
        String requested = c.commandJob() != null && c.commandJob() == claimed.id()
                && c.commandLease() != null && c.commandLease() == claimed.leaseNumber()
                ? c.commandResult() : null;
        boolean manual = claimed.payload().path("manual").asBoolean(false);
        int duration = Math.max(2, Math.min(120, claimed.payload().path("durationSeconds").asInt(12)));
        boolean due = !manual && jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM attempts WHERE job_id=:id AND lease_number=:lease
                    AND started_at + :duration * interval '1 second' <= clock_timestamp())
                """).param("id", claimed.id()).param("lease", claimed.leaseNumber())
                .param("duration", duration).query(Boolean.class).single();
        if (requested != null || due) {
            boolean success = requested == null ? !claimed.payload().path("fail").asBoolean(false)
                    : requested.equals("success");
            jobs.finish(claimed.id(), claimed.leaseNumber(), success
                    ? JobResult.success() : JobResult.failure("DEMO_HANDLER_FAILURE"));
            clearCommand(workerId);
            return false;
        }
        return true;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean requestResult(long jobId, long lease, boolean success) {
        var detail = jobs.find(jobId);
        if (detail.isEmpty() || detail.get().job().workerId() == null) return false;
        String owner = detail.get().job().workerId();
        Optional<Control> c = lock(owner);
        if (c.isEmpty() || !c.get().status().equals("online") || c.get().commandJob() != null) return false;
        Job actual = jobs.find(jobId).orElseThrow().job();
        if (actual.state() != JobState.running || actual.leaseNumber() != lease
                || !owner.equals(actual.workerId())) return false;
        return jdbc.sql("""
                UPDATE workers SET command_job_id=:job, command_lease=:lease, command_result=:result
                WHERE id=:id
                """).param("job", jobId).param("lease", lease)
                .param("result", success ? "success" : "failure").param("id", owner).update() == 1;
    }

    /** Inject a recorded delayed packet from a paused (never killed) attempt. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<FinishOutcome> sendLate(long jobId, long lease) {
        Optional<String> owner = jdbc.sql("""
                SELECT worker_id FROM reportable_leases WHERE job_id=:job AND lease_number=:lease
                """).param("job", jobId).param("lease", lease).query(String.class).optional();
        if (owner.isEmpty()) return Optional.empty();
        var worker = lock(owner.get());
        if (worker.isEmpty() || worker.get().status().equals("killed")) return Optional.empty();
        return Optional.of(jobs.finish(jobId, lease, JobResult.success()));
    }

    public List<WorkerInfo> list() {
        return jdbc.sql("""
                SELECT w.*, j.id AS job_id, j.lease_expires_at,
                       CASE WHEN w.last_heartbeat <= clock_timestamp() - interval '8 seconds'
                            THEN 'expired' ELSE w.status END AS display_status,
                       (w.status='killed' AND w.restarted_as IS NULL AND NOT w.restart_requested
                         AND j.id IS NULL AND w.last_heartbeat <= clock_timestamp() - interval '8 seconds')
                          AS restartable
                FROM workers w LEFT JOIN jobs j ON j.worker_id=w.id AND j.state IN ('running','cancelling')
                ORDER BY w.started_at, w.id
                """).query((r, i) -> new WorkerInfo(r.getString("id"), r.getString("display_status"),
                r.getString("status"), r.getObject("started_at", OffsetDateTime.class).toInstant(),
                r.getObject("last_heartbeat", OffsetDateTime.class).toInstant(),
                r.getObject("job_id", Long.class),
                r.getObject("lease_expires_at", OffsetDateTime.class) == null ? null
                        : r.getObject("lease_expires_at", OffsetDateTime.class).toInstant(),
                r.getBoolean("restartable"), r.getString("restarted_as"))).list();
    }

    public List<ReportableLease> reportable(long jobId) {
        return jdbc.sql("""
                SELECT r.job_id, r.lease_number, r.worker_id FROM reportable_leases r
                JOIN workers w ON w.id=r.worker_id WHERE r.job_id=:id AND w.status <> 'killed'
                ORDER BY r.lease_number
                """).param("id", jobId).query((r, i) -> new ReportableLease(
                r.getLong("job_id"), r.getLong("lease_number"), r.getString("worker_id"))).list();
    }

    private void touch(String id) {
        jdbc.sql("UPDATE workers SET last_heartbeat=clock_timestamp() WHERE id=:id").param("id", id).update();
    }

    private boolean busy(String id) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM jobs WHERE worker_id=:id AND state IN ('running','cancelling'))
                """).param("id", id).query(Boolean.class).single();
    }

    private void setStatus(String id, String status) {
        jdbc.sql("UPDATE workers SET status=:status WHERE id=:id").param("status", status).param("id", id).update();
    }

    private void clearCommand(String id) {
        jdbc.sql("""
                UPDATE workers SET command_job_id=NULL, command_lease=NULL, command_result=NULL WHERE id=:id
                """).param("id", id).update();
    }

    private void workerEvent(String id, String event) {
        jdbc.sql("""
                INSERT INTO events (job_id, type, details)
                SELECT j.id, :event, jsonb_build_object('workerId', j.worker_id, 'leaseNumber', j.lease_number)
                FROM jobs j WHERE j.worker_id=:id AND j.state IN ('running','cancelling')
                """).param("id", id).param("event", event).update();
    }
}
