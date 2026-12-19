CREATE TABLE saved_documents (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('RESUME', 'JOB_DESCRIPTION')),
    name VARCHAR(100) NOT NULL,
    content TEXT NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE INDEX saved_documents_account_updated_idx ON saved_documents (account_id, updated_at DESC, id);
