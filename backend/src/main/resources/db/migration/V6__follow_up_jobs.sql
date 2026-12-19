-- Existing sessions already contain their generated questions. Only new work needs a claim.
CREATE TABLE follow_up_jobs (
    interview_id UUID NOT NULL REFERENCES interviews(id) ON DELETE CASCADE,
    turn_id UUID NOT NULL,
    claim_id UUID NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('PROCESSING', 'FAILED', 'COMPLETED')),
    lease_until TIMESTAMP WITH TIME ZONE,
    PRIMARY KEY (interview_id, turn_id),
    CHECK ((state = 'PROCESSING') = (lease_until IS NOT NULL))
);
