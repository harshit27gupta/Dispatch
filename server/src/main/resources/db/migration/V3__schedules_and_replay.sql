CREATE TABLE schedules (
    id BIGINT GENERATED ALWAYS AS IDENTITY CONSTRAINT schedules_pk PRIMARY KEY,
    name TEXT NOT NULL,
    queue TEXT NOT NULL,
    payload JSONB NOT NULL,
    priority INTEGER NOT NULL CONSTRAINT schedules_priority CHECK (priority BETWEEN 1 AND 3),
    interval_seconds INTEGER NOT NULL CONSTRAINT schedules_interval CHECK (interval_seconds BETWEEN 1 AND 86400),
    runs INTEGER NOT NULL CONSTRAINT schedules_runs CHECK (runs BETWEEN 1 AND 100),
    generated INTEGER NOT NULL DEFAULT 0,
    next_planned_at TIMESTAMPTZ NOT NULL,
    max_failures INTEGER NOT NULL DEFAULT 1,
    max_crashes INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT schedules_generated CHECK (generated BETWEEN 0 AND runs),
    CONSTRAINT schedules_budgets CHECK (max_failures BETWEEN 1 AND 100 AND max_crashes BETWEEN 1 AND 100)
);

ALTER TABLE jobs
    ADD COLUMN schedule_id BIGINT CONSTRAINT jobs_schedule_fk REFERENCES schedules(id),
    ADD COLUMN replay_of BIGINT CONSTRAINT jobs_replay_of_fk REFERENCES jobs(id),
    ADD COLUMN replay_root BIGINT CONSTRAINT jobs_replay_root_fk REFERENCES jobs(id),
    ADD CONSTRAINT jobs_schedule_occurrence_unique UNIQUE (schedule_id, planned_at),
    ADD CONSTRAINT jobs_replay_pair CHECK ((replay_of IS NULL) = (replay_root IS NULL));

CREATE UNIQUE INDEX jobs_one_active_replay ON jobs (replay_root)
WHERE replay_root IS NOT NULL
  AND state IN ('scheduled','queued','running','retrying','cancelling');

CREATE INDEX schedules_due_idx ON schedules (next_planned_at, id)
WHERE generated < runs;
