ALTER TABLE jobs
    DROP CONSTRAINT jobs_state_valid,
    DROP CONSTRAINT jobs_owner_matches_state,
    DROP CONSTRAINT jobs_lease_once_started,
    DROP CONSTRAINT jobs_finished_matches_state,
    ADD COLUMN planned_at TIMESTAMPTZ,
    ADD COLUMN failure_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN crash_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN max_failures INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN max_crashes INTEGER NOT NULL DEFAULT 1;

UPDATE jobs SET planned_at = due_at;
UPDATE jobs SET lease_expires_at = clock_timestamp() + interval '8 seconds'
WHERE state = 'running' AND lease_expires_at IS NULL;
UPDATE jobs SET failure_count = 1 WHERE state = 'dead';

ALTER TABLE jobs
    ALTER COLUMN planned_at SET DEFAULT CURRENT_TIMESTAMP,
    ALTER COLUMN planned_at SET NOT NULL,
    ADD CONSTRAINT jobs_state_valid CHECK (
        state IN ('scheduled','queued','running','retrying','cancelling','succeeded','dead','cancelled')
    ),
    ADD CONSTRAINT jobs_owner_matches_state CHECK (
        (state IN ('running','cancelling')) = (worker_id IS NOT NULL)
    ),
    ADD CONSTRAINT jobs_lease_once_started CHECK (
        state NOT IN ('running','cancelling','succeeded','dead') OR lease_number > 0
    ),
    ADD CONSTRAINT jobs_finished_matches_state CHECK (
        (state IN ('succeeded','dead','cancelled')) = (finished_at IS NOT NULL)
    ),
    ADD CONSTRAINT jobs_expiry_matches_state CHECK (
        (state IN ('running','cancelling')) = (lease_expires_at IS NOT NULL)
    ),
    ADD CONSTRAINT jobs_retry_budgets CHECK (
        max_failures BETWEEN 1 AND 100 AND max_crashes BETWEEN 1 AND 100
        AND failure_count BETWEEN 0 AND max_failures
        AND crash_count BETWEEN 0 AND max_crashes
    );

ALTER TABLE attempts DROP CONSTRAINT attempts_state_valid,
    ADD CONSTRAINT attempts_state_valid CHECK (
        state IN ('running','succeeded','failed','expired','cancelled')
    );

CREATE INDEX jobs_expiry_idx ON jobs (lease_expires_at, id)
WHERE state IN ('running','cancelling');
CREATE INDEX jobs_pending_due_idx ON jobs (due_at, id)
WHERE state IN ('scheduled','retrying');
