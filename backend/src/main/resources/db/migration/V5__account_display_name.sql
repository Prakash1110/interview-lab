-- Existing accounts can choose a display name after signing in.
ALTER TABLE app_users ADD COLUMN display_name VARCHAR(80);
