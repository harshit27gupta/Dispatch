package com.dispatch;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobStore;
import com.dispatch.jobs.SubmitJob;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"api", "test"})
abstract class PostgresITSupport {
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.1"))
                    .withCommand("postgres", "-c", "max_connections=120");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 55);
        registry.add("spring.datasource.hikari.minimum-idle", () -> 0);
    }

    @Autowired JobStore store;
    @Autowired JdbcTemplate sql;
    @Autowired ObjectMapper json;

    @BeforeEach
    void resetDatabase() {
        sql.execute("TRUNCATE reportable_leases, workers, events, attempts, jobs, schedules RESTART IDENTITY");
    }

    @AfterEach
    void assertActiveLeaseInvariant() {
        assertThat(count("""
                SELECT count(*) FROM jobs j
                WHERE j.state IN ('running','cancelling')
                  AND (SELECT count(*) FROM attempts a
                       WHERE a.job_id = j.id AND a.state = 'running'
                         AND a.lease_number = j.lease_number
                         AND a.worker_id = j.worker_id) <> 1
                """)).as("every running job has one matching running attempt").isZero();
        assertThat(count("""
                SELECT count(*) FROM attempts a JOIN jobs j ON j.id = a.job_id
                WHERE a.state = 'running'
                  AND (j.state NOT IN ('running','cancelling')
                       OR a.lease_number <> j.lease_number
                       OR a.worker_id IS DISTINCT FROM j.worker_id)
                """)).as("no other running attempt exists").isZero();
    }

    long count(String query, Object... parameters) {
        return sql.queryForObject(query, Long.class, parameters);
    }

    Job submit(String name, int priority) {
        return store.submit(new SubmitJob(name, "default", json.createObjectNode(),
                priority, null, null)).job();
    }

    // Fixture for testing finish independently of the claim implementation.
    // This is not the scheduler's claim method: no selection, ordering or concurrency.
    Job runningFixture() {
        Job job = submit("finish-fixture", 2);
        sql.update("""
                UPDATE jobs SET state = 'running', lease_number = 5, worker_id = 'fixture-worker', lease_expires_at = clock_timestamp() + interval '1 minute'
                WHERE id = ?
                """, job.id());
        sql.update("""
                INSERT INTO attempts (job_id, lease_number, worker_id, state)
                VALUES (?, 5, 'fixture-worker', 'running')
                """, job.id());
        return store.find(job.id()).orElseThrow().job();
    }

    // Cleanup never replaces an exception raised by a worker or assertion.
    // Callers assert termination after the try/finally on the success path.
    boolean stopWorkers(ExecutorService workers) {
        workers.shutdownNow();
        try {
            return workers.awaitTermination(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
