CREATE TABLE workers (
    id TEXT CONSTRAINT workers_pk PRIMARY KEY,
    status TEXT NOT NULL DEFAULT 'online' CONSTRAINT workers_status_valid
        CHECK (status IN ('online','paused','killed')),
    started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_heartbeat TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    restart_requested BOOLEAN NOT NULL DEFAULT FALSE,
    restarted_as TEXT CONSTRAINT workers_restart_fk REFERENCES workers(id),
    command_job_id BIGINT CONSTRAINT workers_command_job_fk REFERENCES jobs(id),
    command_lease BIGINT,
    command_result TEXT CONSTRAINT workers_command_result_valid CHECK (command_result IN ('success','failure')),
    CONSTRAINT workers_command_complete CHECK (
        (command_job_id IS NULL) = (command_lease IS NULL)
        AND (command_job_id IS NULL) = (command_result IS NULL)
    )
);

CREATE TABLE reportable_leases (
    job_id BIGINT NOT NULL,
    lease_number BIGINT NOT NULL,
    worker_id TEXT NOT NULL CONSTRAINT reportable_worker_fk REFERENCES workers(id),
    CONSTRAINT reportable_leases_pk PRIMARY KEY (job_id, lease_number),
    CONSTRAINT reportable_attempt_fk FOREIGN KEY (job_id, lease_number)
        REFERENCES attempts(job_id, lease_number)
);

CREATE UNIQUE INDEX jobs_worker_one_active ON jobs (worker_id)
WHERE state IN ('running','cancelling');
