-- Leave the original transcript, version, ownership and timestamps untouched.
-- V8 fills the new columns for registered users and unclaimed guest sessions.
ALTER TABLE interviews ADD COLUMN title TEXT;
ALTER TABLE interviews ADD COLUMN interview_type VARCHAR(20);
ALTER TABLE interviews ADD COLUMN difficulty VARCHAR(10);
ALTER TABLE interviews ADD COLUMN provider VARCHAR(16);
ALTER TABLE interviews ADD COLUMN status VARCHAR(16);
ALTER TABLE interviews ADD COLUMN completed_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE interviews ADD COLUMN overall_score NUMERIC(16, 12);
ALTER TABLE interviews ADD COLUMN question_count INTEGER;
ALTER TABLE interviews ADD COLUMN answered_count INTEGER;
