CREATE TABLE jobs (
    id BIGINT GENERATED ALWAYS AS IDENTITY CONSTRAINT jobs_pk PRIMARY KEY,
    name TEXT CONSTRAINT jobs_name_required NOT NULL,
    queue TEXT CONSTRAINT jobs_queue_required NOT NULL,
    payload JSONB CONSTRAINT jobs_payload_required NOT NULL,
    priority INTEGER CONSTRAINT jobs_priority_required NOT NULL DEFAULT 2
        CONSTRAINT jobs_priority_range CHECK (priority BETWEEN 1 AND 3),
    state TEXT CONSTRAINT jobs_state_required NOT NULL DEFAULT 'queued'
        CONSTRAINT jobs_state_valid CHECK (state IN ('queued', 'running', 'succeeded', 'dead')),
    due_at TIMESTAMPTZ CONSTRAINT jobs_due_at_required NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_number BIGINT CONSTRAINT jobs_lease_number_required NOT NULL DEFAULT 0
        CONSTRAINT jobs_lease_nonnegative CHECK (lease_number >= 0),
    lease_expires_at TIMESTAMPTZ,
    worker_id TEXT,
    idempotency_key TEXT CONSTRAINT jobs_idempotency_key_unique UNIQUE
        CONSTRAINT jobs_idempotency_key_not_blank CHECK (btrim(idempotency_key) <> ''),
    created_at TIMESTAMPTZ CONSTRAINT jobs_created_at_required NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    CONSTRAINT jobs_owner_matches_state CHECK ((state = 'running') = (worker_id IS NOT NULL)),
    CONSTRAINT jobs_lease_once_started CHECK (
        state NOT IN ('running', 'succeeded', 'dead') OR lease_number > 0
    ),
    CONSTRAINT jobs_finished_matches_state CHECK (
        (state IN ('succeeded', 'dead')) = (finished_at IS NOT NULL)
    )
);

CREATE TABLE attempts (
    id BIGINT GENERATED ALWAYS AS IDENTITY CONSTRAINT attempts_pk PRIMARY KEY,
    job_id BIGINT CONSTRAINT attempts_job_id_required NOT NULL CONSTRAINT attempts_job_fk REFERENCES jobs(id),
    lease_number BIGINT CONSTRAINT attempts_lease_number_required NOT NULL CONSTRAINT attempts_lease_positive CHECK (lease_number > 0),
    worker_id TEXT CONSTRAINT attempts_worker_id_required NOT NULL,
    state TEXT CONSTRAINT attempts_state_required NOT NULL CONSTRAINT attempts_state_valid CHECK (state IN ('running', 'succeeded', 'failed')),
    started_at TIMESTAMPTZ CONSTRAINT attempts_started_at_required NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    error TEXT,
    CONSTRAINT attempts_job_lease_unique UNIQUE (job_id, lease_number),
    CONSTRAINT attempts_finished_matches_state CHECK (
        (state = 'running') = (finished_at IS NULL)
    )
);

CREATE UNIQUE INDEX attempts_one_running_per_job
    ON attempts (job_id)
    WHERE state = 'running';

CREATE TABLE events (
    id BIGINT GENERATED ALWAYS AS IDENTITY CONSTRAINT events_pk PRIMARY KEY,
    job_id BIGINT CONSTRAINT events_job_id_required NOT NULL CONSTRAINT events_job_fk REFERENCES jobs(id),
    type TEXT CONSTRAINT events_type_required NOT NULL,
    details JSONB CONSTRAINT events_details_required NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ CONSTRAINT events_created_at_required NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX jobs_claim_idx
    ON jobs (priority DESC, due_at ASC, id ASC)
    WHERE state = 'queued';

CREATE INDEX jobs_state_id_idx ON jobs (state, id);
CREATE INDEX events_job_id_idx ON events (job_id, id);
