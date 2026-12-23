package com.dispatch;

import com.dispatch.jobs.Job;
import com.dispatch.jobs.JobDetail;
import com.dispatch.jobs.JobPage;
import com.dispatch.jobs.SubmitJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

class JobSubmissionIT extends PostgresITSupport {
    @Autowired TestRestTemplate http;

    private SubmitJob request(String key) {
        return new SubmitJob("mail", "default", json.createObjectNode().put("email", "example"),
                2, null, key);
    }

    @Test
    void createAndReadJob() {
        ResponseEntity<Job> inserted = http.postForEntity("/jobs", request(null), Job.class);
        assertThat(inserted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Job job = inserted.getBody();
        assertThat(job).isNotNull();
        assertThat(job.state().name()).isEqualTo("queued");
        assertThat(job.leaseNumber()).isZero();
        assertThat(job.dueAt()).isEqualTo(job.createdAt());
        JobDetail detail = http.getForObject("/jobs/" + job.id(), JobDetail.class);
        assertThat(detail.job()).isEqualTo(job);
        assertThat(detail.attempts()).isEmpty();
        assertThat(detail.events()).singleElement().satisfies(event ->
                assertThat(event.type()).isEqualTo("created"));
        assertThat(http.getForEntity("/jobs/999999", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void repeatedRequestReturnsOriginalWithoutAnExtraEvent() {
        SubmitJob request = request("stable");
        var first = http.postForEntity("/jobs", request, Job.class);
        var second = http.postForEntity("/jobs", request, Job.class);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(count("SELECT count(*) FROM events WHERE type='created'")).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentRequestReturnsConflict() {
        SubmitJob original = request("conflict");
        assertThat(http.postForEntity("/jobs", original, Job.class).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        List<SubmitJob> conflicts = List.of(
                new SubmitJob("other", original.queue(), original.payload(), 2, null, "conflict"),
                new SubmitJob(original.name(), "other", original.payload(), 2, null, "conflict"),
                new SubmitJob(original.name(), original.queue(), json.createObjectNode(), 2, null, "conflict"),
                new SubmitJob(original.name(), original.queue(), original.payload(), 3, null, "conflict"),
                new SubmitJob(original.name(), original.queue(), original.payload(), 2,
                        Instant.parse("2030-01-01T00:00:00Z"), "conflict"));
        for (SubmitJob changed : conflicts) {
            assertThat(http.postForEntity("/jobs", changed, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.CONFLICT);
        }
        assertThat(count("SELECT count(*) FROM jobs")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM events")).isEqualTo(1);
    }

    @Test
    @Timeout(60)
    void twentySimultaneousSubmissionsCreateOneJob() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(20);
        CyclicBarrier start = new CyclicBarrier(20);
        List<Future<ResponseEntity<Job>>> submissions = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                submissions.add(threads.submit(() -> {
                    start.await(15, TimeUnit.SECONDS);
                    return http.postForEntity("/jobs", request("concurrent"), Job.class);
                }));
            }
            var ids = new HashSet<Long>();
            int created = 0;
            for (Future<ResponseEntity<Job>> future : submissions) {
                ResponseEntity<Job> response = future.get(30, TimeUnit.SECONDS);
                assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.OK);
                if (response.getStatusCode() == HttpStatus.CREATED) {
                    created++;
                }
                ids.add(response.getBody().id());
            }
            assertThat(created).isEqualTo(1);
            assertThat(ids).hasSize(1);
            assertThat(count("SELECT count(*) FROM jobs")).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM events WHERE type='created'")).isEqualTo(1);
        } finally {
            threads.shutdownNow();
            assertThat(threads.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void absentKeyAllowsSeparateJobsAndPaginationFiltersState() {
        Job one = http.postForObject("/jobs", request(null), Job.class);
        Job two = http.postForObject("/jobs", request(null), Job.class);
        assertThat(one.id()).isNotEqualTo(two.id());
        JobPage page = http.getForObject("/jobs?state=queued&page=0&size=1", JobPage.class);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.jobs()).containsExactly(one);
        JobPage next = http.getForObject("/jobs?state=queued&page=1&size=1", JobPage.class);
        assertThat(next.jobs()).containsExactly(two);
        assertThat(http.getForObject("/jobs?state=dead", JobPage.class).jobs()).isEmpty();
    }

    @Test
    void rejectsBlankKeyAndOutOfRangePriority() {
        assertThat(http.postForEntity("/jobs", request("   "), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        SubmitJob bad = new SubmitJob("mail", "default", json.createObjectNode(), 4, null, null);
        assertThat(http.postForEntity("/jobs", bad, String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count("SELECT count(*) FROM jobs")).isZero();
    }

    @Test
    void explicitNullPayloadReturnsBadRequest() {
        var body = json.createObjectNode().put("name", "mail").put("queue", "default");
        body.putNull("payload");
        assertThat(http.postForEntity("/jobs", body, String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count("SELECT count(*) FROM jobs")).isZero();
        assertThat(count("SELECT count(*) FROM events")).isZero();
    }

    @Test
    void idempotencyKeyOverTwoHundredCharactersReturnsBadRequest() {
        assertThat(http.postForEntity("/jobs", request("x".repeat(201)), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count("SELECT count(*) FROM jobs")).isZero();
        assertThat(count("SELECT count(*) FROM events")).isZero();
        assertThat(http.postForEntity("/jobs", request("x".repeat(200)), Job.class).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "queue", "idempotencyKey", "payload-string", "payload-key", "payload-array"})
    void nullCharacterAnywhereReturnsBadRequest(String location) {
        String invalid = "bad" + (char) 0 + "value";
        var body = json.createObjectNode().put("name", "mail").put("queue", "default");
        var payload = body.putObject("payload");
        switch (location) {
            case "name", "queue", "idempotencyKey" -> body.put(location, invalid);
            case "payload-string" -> body.put("payload", invalid);
            case "payload-key" -> payload.putObject("nested").put(invalid, "value");
            case "payload-array" -> payload.putArray("nested").addObject().put("text", invalid);
            default -> throw new AssertionError(location);
        }
        assertThat(http.postForEntity("/jobs", body, String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count("SELECT count(*) FROM jobs")).isZero();
        assertThat(count("SELECT count(*) FROM events")).isZero();
    }
}
