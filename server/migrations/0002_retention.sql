-- Before the first live import, require every row to have an explicit retention limit.
ALTER TABLE articles ADD COLUMN expires_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE articles ALTER COLUMN expires_at DROP DEFAULT;
CREATE INDEX articles_expiry ON articles (channel, expires_at);
