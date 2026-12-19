-- The worker now polls evaluation_jobs directly. It already holds the state, due time,
-- attempts and claim ID for every job. Only the redundant delivery records are removed.
DROP TABLE evaluation_outbox;
