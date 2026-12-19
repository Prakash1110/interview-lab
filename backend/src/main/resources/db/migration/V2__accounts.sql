CREATE TABLE app_users (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(60) NOT NULL
);

CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    refresh_hash VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX auth_sessions_expiry_idx ON auth_sessions (expires_at);

-- Existing rows retain their browser workspace until the owner explicitly links them.
ALTER TABLE interviews ADD COLUMN account_id UUID REFERENCES app_users(id);
ALTER TABLE interviews ALTER COLUMN workspace DROP NOT NULL;
ALTER TABLE interviews ADD CONSTRAINT interviews_one_owner CHECK (
    (account_id IS NULL AND workspace IS NOT NULL) OR
    (account_id IS NOT NULL AND workspace IS NULL)
);
CREATE INDEX interviews_account_updated_idx ON interviews (account_id, updated_at DESC, id);
