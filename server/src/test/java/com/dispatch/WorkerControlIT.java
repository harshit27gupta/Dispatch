package com.dispatch;

import com.dispatch.jobs.*;
import com.dispatch.worker.WorkerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class WorkerControlIT extends PostgresITSupport {
    @Autowired WorkerRegistry workers;

    private Job manual() {
        return store.submit(new SubmitJob("manual-demo", "default",
                json.createObjectNode().put("manual", true), 2, null, null, 2, 3)).job();
    }

    private void expire(Job job) {
        sql.update("UPDATE jobs SET lease_expires_at=clock_timestamp()-interval '1 second' WHERE id=?", job.id());
    }

    @Test
    void pauseKeepsAttemptAndPermitsLatePacketBeforeExpiry() {
        workers.register("alpha");
        Job job = manual();
        Job claimed = workers.claim("alpha").orElseThrow();
        assertThat(workers.control("alpha", "pause")).isTrue();
        assertThat(workers.advance("alpha", claimed)).isTrue();
        assertThat(store.find(job.id()).orElseThrow().job().state()).isEqualTo(JobState.running);
        assertThat(workers.sendLate(job.id(), claimed.leaseNumber())).contains(FinishOutcome.ACCEPTED);
        assertThat(workers.sendLate(job.id(), claimed.leaseNumber())).contains(FinishOutcome.REJECTED);
        assertThat(workers.control("alpha", "resume")).isTrue();
        assertThat(workers.advance("alpha", claimed)).isFalse();
    }

    @Test
    void pauseExpiryReassignsAndRejectsOldResultEvenAfterTerminalState() {
        workers.register("alpha");
        workers.register("beta");
        manual();
        Job old = workers.claim("alpha").orElseThrow();
        assertThat(workers.control("alpha", "pause")).isTrue();
        assertThat(workers.claim("beta")).isEmpty();
        expire(old);
        assertThat(store.maintain()).isEqualTo(1);
        assertThat(workers.sendLate(old.id(), old.leaseNumber())).contains(FinishOutcome.REJECTED);
        Job newLease = workers.claim("beta").orElseThrow();
        assertThat(newLease.leaseNumber()).isEqualTo(old.leaseNumber()+1);
        assertThat(workers.sendLate(old.id(), old.leaseNumber())).contains(FinishOutcome.REJECTED);
        store.cancel(old.id());
        assertThat(workers.advance("beta", newLease)).isFalse();
        assertThat(store.find(old.id()).orElseThrow().job().state()).isEqualTo(JobState.cancelled);
        assertThat(workers.sendLate(old.id(), old.leaseNumber())).contains(FinishOutcome.REJECTED);
    }

    @Test
    void killedIncarnationCannotReportAndRestartUsesDifferentId() {
        workers.register("alpha");
        manual();
        Job old = workers.claim("alpha").orElseThrow();
        assertThat(workers.control("alpha", "pause")).isTrue();
        assertThat(workers.control("alpha", "kill")).isTrue();
        assertThat(workers.sendLate(old.id(), old.leaseNumber())).isEmpty();
        assertThat(workers.advance("alpha", old)).isFalse();
        assertThat(workers.control("alpha", "restart")).isFalse();
        expire(old);
        sql.update("UPDATE workers SET last_heartbeat=clock_timestamp()-interval '9 seconds' WHERE id='alpha'");
        store.maintain();
        assertThat(workers.control("alpha", "restart")).isTrue();
        assertThat(workers.restartIfRequested("alpha", "alpha-next")).isTrue();
        assertThat(workers.restartIfRequested("alpha", "alpha-extra")).isFalse();
        Job newLease = workers.claim("alpha-next").orElseThrow();
        assertThat(newLease.workerId()).isEqualTo("alpha-next");
        assertThat(newLease.leaseNumber()).isEqualTo(old.leaseNumber()+1);
        assertThat(workers.claim("alpha")).isEmpty();
    }

    @Test
    void demoCommandIsConsumedByWorkerAndSecondClaimWaitsForFreeSlot() {
        workers.register("alpha");
        manual();
        manual();
        Job claimed = workers.claim("alpha").orElseThrow();
        assertThat(workers.claim("alpha")).isEmpty();
        assertThat(workers.requestResult(claimed.id(), claimed.leaseNumber(), false)).isTrue();
        assertThat(workers.advance("alpha", claimed)).isFalse();
        assertThat(store.find(claimed.id()).orElseThrow().job().state()).isEqualTo(JobState.retrying);
        assertThat(workers.claim("alpha")).isPresent();
    }
}
