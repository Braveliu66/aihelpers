CREATE TABLE IF NOT EXISTS app_account (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username text NOT NULL UNIQUE,
    password_hash text NOT NULL
);
CREATE TABLE IF NOT EXISTS app_session (
    digest bytea PRIMARY KEY,
    account_id bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    expires_at timestamptz NOT NULL DEFAULT now() + interval '15 minutes'
);
CREATE INDEX IF NOT EXISTS app_session_expiry ON app_session (expires_at);
