# Dispatch

Milestone 1 is a PostgreSQL-backed job submission, claim and completion scaffold.
The existing UI in `ui/` remains an independent, frozen simulation.

## Setup

Requirements: Java 21, Docker with Compose, and a network connection for Maven dependencies and images.

```sh
docker compose up --build
```

This starts PostgreSQL, one API process and one worker process from the same Java code.
For additional worker processes, use `docker compose up --scale worker=3`.
The worker uses a demonstration success handler and performs no external side effects.

For local development with PostgreSQL in Docker:

```sh
docker compose up -d postgres
cd server
./mvnw spring-boot:run -Dspring-boot.run.profiles=api
```

In a second terminal, from `server/`:
```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=worker
```

Submit a job:

```sh
curl -i http://localhost:8080/jobs \
  -H 'Content-Type: application/json' \
  -d '{"name":"email","queue":"default","payload":{"recipient":"demo"},"priority":2,"idempotencyKey":"demo-1"}'
```

Read details with `GET /jobs/{id}` and list with
`GET /jobs?state=queued&page=0&size=20` (page is zero-based, size 1–100).
Priority 3 is highest. When dueAt is omitted, the job is due immediately by the
database clock. Equal idempotent requests return the current existing job (200);
a conflicting request returns 409; new submissions return 201. The created event
keeps the original explicit due time (or null for immediate) for replay comparison.
Database-generated timestamps are used throughout.

## Run the tests

From the repository root:

```sh
cd server && ./mvnw verify
```

JUnit 5 and Testcontainers launch real PostgreSQL 18.1, the same image as Compose.
No mock data sources or H2. The integration tests run during Maven Failsafe's
integration-test and verify phases. The suite is deliberately red until you write
the two JobStore methods. No tests are disabled. CI runs the same command.

The 50-worker test is a correctness test; it is not a throughput benchmark.

## Implementation contract

Only `JobStore.claim` and `JobStore.finish` are left to the developer. The lease
is a fencing number, not an execution guarantee. Accepted claim and completion
events use types `claimed`, `succeeded` and `dead`. Rejected results for known
jobs use `result_rejected` with numeric `submittedLease` and `currentLease` in
the event details. Unknown job IDs return NOT_FOUND. The worker field
is cleared on terminal jobs. Failed attempts retain the error.

## Not implemented yet

- Claim and finish method bodies (intentionally left for Harshit).
- Heartbeats and lease expiry/recovery: if a worker dies after claiming a job,
  that job stays running until Milestone 2.
- Retries, cancellation, recurring schedules and replay.
- Connecting the UI to the API.
