package com.dispatch;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobDetail;
import com.dispatch.jobs.JobResult;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TransactionRollbackIT extends PostgresITSupport {
    @Test
    void claimRollsBackWhenAttemptInsertFails() {
        Job job = submit("claim-attempt", 2);
        JobDetail before = store.find(job.id()).orElseThrow();
        withFailingTrigger("attempts", "INSERT", () -> store.claim("worker"));
        assertThat(store.find(job.id()).orElseThrow()).isEqualTo(before);
    }

    @Test
    void claimRollsBackWhenEventInsertFails() {
        Job job = submit("claim-event", 2);
        JobDetail before = store.find(job.id()).orElseThrow();
        withFailingTrigger("events", "INSERT", () -> store.claim("worker"));
        assertThat(store.find(job.id()).orElseThrow()).isEqualTo(before);
    }

    @Test
    void finishRollsBackWhenAttemptUpdateFails() {
        Job job = runningFixture();
        JobDetail before = store.find(job.id()).orElseThrow();
        withFailingTrigger("attempts", "UPDATE",
                () -> store.finish(job.id(), job.leaseNumber(), JobResult.success()));
        assertThat(store.find(job.id()).orElseThrow()).isEqualTo(before);
    }

    @Test
    void finishRollsBackWhenEventInsertFails() {
        Job job = runningFixture();
        JobDetail before = store.find(job.id()).orElseThrow();
        withFailingTrigger("events", "INSERT",
                () -> store.finish(job.id(), job.leaseNumber(), JobResult.success()));
        assertThat(store.find(job.id()).orElseThrow()).isEqualTo(before);
    }

    @Test
    void submissionRollsBackWhenCreatedEventFails() {
        withFailingTrigger("events", "INSERT", () -> submit("rollback-submission", 2));
        assertThat(count("SELECT count(*) FROM jobs")).isZero();
        assertThat(count("SELECT count(*) FROM events")).isZero();
    }

    private void withFailingTrigger(String table, String operation, Runnable action) {
        // Only fixed table and operation names supplied by the tests are used.
        sql.execute("""
                CREATE FUNCTION dispatch_test_fail() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'dispatch_test_forced_rollback' USING ERRCODE='P0001';
                END;
                $$
                """);
        try {
            sql.execute("CREATE TRIGGER dispatch_test_failure BEFORE " + operation + " ON " + table
                    + " FOR EACH ROW EXECUTE FUNCTION dispatch_test_fail()");
            DataAccessException failure = assertThrows(DataAccessException.class, action::run);
            Throwable cause = failure.getMostSpecificCause();
            assertThat(cause).isInstanceOf(SQLException.class);
            assertThat(((SQLException) cause).getSQLState()).isEqualTo("P0001");
            assertThat(cause.getMessage()).contains("dispatch_test_forced_rollback");
        } finally {
            sql.execute("DROP TRIGGER IF EXISTS dispatch_test_failure ON " + table);
            sql.execute("DROP FUNCTION IF EXISTS dispatch_test_fail()");
        }
    }
}
