CREATE TABLE interviews (
    id UUID PRIMARY KEY,
    workspace UUID NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL,
    payload TEXT NOT NULL
);

CREATE INDEX interviews_workspace_updated_idx ON interviews (workspace, updated_at DESC);
