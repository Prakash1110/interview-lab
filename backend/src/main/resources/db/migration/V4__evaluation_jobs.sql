-- Existing interviews need no backfill. Only a submission or an explicit scoring request creates a job.
CREATE TABLE evaluation_jobs (
    interview_id UUID PRIMARY KEY REFERENCES interviews(id) ON DELETE CASCADE,
    event_id UUID NOT NULL UNIQUE,
    state VARCHAR(16) NOT NULL CHECK (state IN ('QUEUED', 'PROCESSING', 'RETRYING', 'FAILED', 'COMPLETED')),
    attempts INTEGER NOT NULL DEFAULT 0,
    due_at TIMESTAMP WITH TIME ZONE NOT NULL,
    source_version BIGINT NOT NULL
);

CREATE INDEX evaluation_lease_idx ON evaluation_jobs(state, due_at);

-- Each delivery carries opaque IDs only. A retry gets a fresh event ID, fencing out late workers.
CREATE TABLE evaluation_outbox (
    event_id UUID PRIMARY KEY,
    interview_id UUID NOT NULL REFERENCES interviews(id) ON DELETE CASCADE,
    dead_letter BOOLEAN NOT NULL,
    publish_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX evaluation_publish_idx ON evaluation_outbox(publish_at);
