# Dispatch

Dispatch implements PostgreSQL-backed job submission, claim, completion and lease recovery.
The approved prototype in `ui/dist/` remains a frozen simulation. The local live console at http://localhost:8080/ uses the same design and reads real PostgreSQL state via the API.

## Setup

Requirements: Java 21, Docker with Compose, and a network connection for Maven dependencies and images.

```sh
docker compose up --build
```

This starts PostgreSQL, one API process and one worker process from the same Java code.
For additional worker processes, use `docker compose up --scale worker=3`.
Workers execute a demonstration handler (default 12 seconds, configurable via
`payload.durationSeconds`, or `payload.manual: true` for operator-controlled
completion). They perform no external side effects.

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
integration-test and verify phases. No tests are disabled. CI runs the same command and then boots the Compose
stack with two worker processes for real failure-recovery and browser smoke
checks. The public prototype is not connected to the local API.

The 50-worker test is a correctness test; it is not a throughput benchmark.

## Implementation contract

The lease
is a fencing number, not an execution guarantee. Accepted claim and completion
events use types `claimed`, `succeeded` and `dead`. Rejected results for known
jobs use `result_rejected` with numeric `submittedLease` and `currentLease` in
the event details. Unknown job IDs return NOT_FOUND. The worker field
is cleared on terminal jobs. Failed attempts retain the error.

## Lease recovery and retry budgets

Workers claim with an eight-second lease, renew it while running and reject
expired or superseded results. The maintenance transaction reclaims expired
leases and moves due scheduled/retrying jobs to queued. Failure and crash
budgets (maxFailures and maxCrashes, default 1 each) are independent. Failures
retry after three seconds while budget remains; crashes requeue immediately.
Cancellation retains an active lease until acknowledgment or expiry.
`POST /jobs/{id}/cancel` requests cancellation.

Jobs may run more than once. Lease fencing rejects stale results, but cannot
undo external side effects. Stop existing worker processes before upgrading
from V1 to V2.

## Recurring schedules and dead-letter replay

`POST /schedules` creates a finite interval schedule (1–100 planned runs);
`GET /schedules` lists them. Unique schedule ID and planned timestamp constrain
occurrence generation even when schedulers run concurrently. Missed runs are
caught up in bounded batches. `POST /jobs/{id}/replay` creates a fresh job for
a dead job while preserving original attempts. A partial unique index limits
each original lineage to one active replay.

## Not implemented yet
- Connecting the UI to the API.
