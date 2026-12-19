ALTER TABLE interviews ALTER COLUMN title SET NOT NULL;
ALTER TABLE interviews ALTER COLUMN interview_type SET NOT NULL;
ALTER TABLE interviews ALTER COLUMN status SET NOT NULL;
ALTER TABLE interviews ALTER COLUMN question_count SET NOT NULL;
ALTER TABLE interviews ALTER COLUMN answered_count SET NOT NULL;

ALTER TABLE interviews ADD CONSTRAINT interviews_summary_type CHECK (
    interview_type IN ('TECHNICAL', 'BEHAVIORAL', 'BALANCED', 'SYSTEM_DESIGN')
    AND (difficulty IS NULL OR (interview_type = 'SYSTEM_DESIGN' AND difficulty IN ('EASY', 'MEDIUM', 'HARD')))
);
ALTER TABLE interviews ADD CONSTRAINT interviews_summary_status CHECK (
    (status = 'IN_PROGRESS' AND completed_at IS NULL AND overall_score IS NULL)
    OR (status = 'COMPLETED' AND completed_at IS NOT NULL AND (overall_score IS NULL OR overall_score BETWEEN 0 AND 10))
);
ALTER TABLE interviews ADD CONSTRAINT interviews_summary_counts CHECK (
    question_count >= 0 AND answered_count >= 0
);

-- Grouping reads only these fields. V2 already indexes account_id, updated_at DESC, id
-- in the exact order used by the history page and latest-score query.
CREATE INDEX interviews_dashboard_idx ON interviews
    (account_id, status, interview_type, difficulty, provider, overall_score);
