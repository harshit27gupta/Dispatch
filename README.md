# Dispatch — distributed job scheduler

Dispatch is a Java 21 / Spring Boot job scheduler backed by PostgreSQL, with
independent worker processes, fenced leases, durable attempts and a five-page
operator console. It is a learning project with inert demonstration handlers:
the scheduler and database are real, and jobs may run more than once.

[Approved simulated UI](https://dispatch-scheduler-console.frostyjade128.chatgpt.site)
· [Verified CI](https://github.com/harshit27gupta/Dispatch/actions/runs/51288922912)
· [Integration reports](https://github.com/harshit27gupta/Dispatch/actions/runs/51288922912/artifacts/17643397506)
· [Compose/browser evidence](https://github.com/harshit27gupta/Dispatch/actions/runs/51288922912/artifacts/17642509490)

![Live console showing a real completed demo job and persisted attempt/event history](docs/evidence/live-console.png)

## Architecture

```mermaid
flowchart LR
    UI["Live console (HTML / JS / CSS)"] --> API["Spring Boot API"]
    API -->|submit / read / control| PG[("PostgreSQL 18.1")]
    W1["Worker process A"] -->|claim / heartbeat / finish| PG
    W2["Worker process B"] -->|claim / heartbeat / finish| PG
    S["Maintenance in API and workers"] -->|expiry / due jobs / occurrences| PG
    PG --- Data["jobs · attempts · events · schedules · workers"]
```

- **Atomic dispatch:** plain JDBC and `FOR UPDATE SKIP LOCKED` select due
  queued jobs by priority (3 highest), due time, then ID. The claim, incremented
  lease, attempt and event commit together.
- **Lease fencing:** only a running job with a matching unexpired lease can accept
  a result. Stale results append `result_rejected` with numeric submitted and
  current lease numbers; they cannot overwrite a newer attempt.
- **Recovery:** eight-second leases, heartbeat renewals, independent failure
  and crash budgets, three-second failure retry delay, and immediate crash
  requeue when budget remains. Cancellation holds the active slot until the
  worker acknowledges or its lease expires.
- **Idempotency:** a unique optional submission key returns the existing job
  for the same request; a different request with that key returns HTTP 409.
- **Recurrence and replay:** row-locked schedule cursors and a unique planned
  occurrence constraint prevent repeated occurrence creation. A partial unique
  index permits only one active replay per original job lineage.
- **Evidence:** all state changes, attempts and relevant rejection events are
  persisted. The API and worker share the same Java codebase; Flyway migrations
  evolve the database without rewriting V1.

## Run it

Requirements: Docker with Compose; Java 21 is required only for running the
Maven tests or backend directly. The containers download dependencies/images on
their first build.

```sh
docker compose up --build --scale worker=2
```

Open **http://localhost:8080/**. Create a job, watch an assigned worker, then
request success/failure, pause the worker, or request cancellation. To see
recovery, pause a worker with a manual job and wait for expiry; a second worker
claims the next lease. Send the recorded late result after reassignment to see
the rejection event. The local console uses persisted server data, not the
browser simulation in `ui/dist/`.

The demo worker handler defaults to 12 seconds; set
`payload.durationSeconds` or `payload.manual: true` to control it.
The **Kill worker** console command cooperatively ends the logical incarnation;
restart creates a different worker ID after its lease expires. The Compose
smoke test separately kills a real Docker worker process and confirms recovery.
A physically killed container must be restarted separately.

### REST example

```sh
curl -i http://localhost:8080/jobs \
  -H 'Content-Type: application/json' \
  -d '{"name":"email","queue":"default","payload":{"task":"demo"},"priority":2,"idempotencyKey":"demo-1","maxFailures":3,"maxCrashes":2}'
```

| Endpoint | Purpose |
| --- | --- |
| POST /jobs | Submit; 201 new, 200 identical key, 409 conflicting key |
| GET /jobs?state=queued&page=0&size=20 | State filter and pagination |
| GET /jobs/{id} | Job details, attempts and events |
| POST /jobs/{id}/cancel | Request cancellation |
| POST /jobs/{id}/replay | Replay a dead job; 409 if lineage has an active replay |
| GET /schedules / POST /schedules | Inspect or create finite recurring schedules |
| GET /workers | Real worker inventory |
| GET /console | Latest 200 jobs and dashboard data |

The database supplies generated timestamps. An omitted due time is immediately
eligible. The original requested due time is recorded for idempotency comparison.
The registered worker commands and late-result endpoint are local demo controls.

## Verification

```sh
cd server && ./mvnw verify
```

JUnit 5, Failsafe and Testcontainers run against PostgreSQL 18.1. The
[successful full run](https://github.com/harshit27gupta/Dispatch/actions/runs/51288922912)
tested commit `01cd76c1ae67e68c83774d12e57a43d50579e4ce`:

- **52 integration tests passed**, zero failures, zero errors, zero skipped.
- Correctness test: 50 concurrent workers process 10,000 jobs; one successful
  attempt per job in that controlled run. This is not a throughput benchmark.
- 10 repetitions race 20 simultaneous completion results; only one is accepted
  per job. Real PostgreSQL triggers test transaction rollback.
- The Compose smoke starts two real workers, drops a worker's heartbeats, kills
  a worker container, and verifies recovery, stale result rejection, replay
  protection and unique recurring occurrences.
- A headless browser creates and completes a persisted job from the live console
  and renders all five pages. The screenshot above is the original CI artifact.

To reproduce the process-level smoke on a disposable local Compose database:

```sh
docker compose up -d --build --scale worker=2
python3 tests/compose_smoke.py
docker compose down -v
```

The final command deletes that disposable database volume. Do not run it on
data you intend to preserve.

## Hosted demo deployment

[Single-VM deployment guide](deploy/README.md) provides a public read-only
console and private operator controls. The live deployment requires a VM and
HTTPS hostname; no public backend URL is currently claimed.

## Limitations

Learning project only. The operator API binds to loopback and PostgreSQL is
private in the hosted deployment. No login, arbitrary code execution, external production
handlers, distributed side-effect deduplication or exactly-once guarantee.
The demo payloads are inert; the original simulation remains available
separately. Stop existing worker processes before upgrading from old schemas.
